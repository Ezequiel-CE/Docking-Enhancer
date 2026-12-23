#include "bt_driver.h"

#include <string.h>

#include "btstack.h"
#include "btstack_tlv.h"
#include "pico/cyw43_arch.h"
#include "pico/stdlib.h"

#define RETRY_US 4000000  // between calls to a host that does not answer
#define GAMEPAD_CLASS 0x002508

static const struct pad_mode *mode, *wanted;
static bool plugged = true, calling;
static uint16_t hid_cid;  // 0 while not connected
static hci_con_handle_t link;
static uint64_t next_call;
static uint8_t packet[1 + PAD_PACKET_MAX];
static size_t packet_len;  // 0 when nothing waits to leave
static uint8_t hid_record[900], id_record[100];
static bool registered;

// ---- One link key for each mode. BTstack's own store keeps one for each host, and here they all share one. ----

struct host { bd_addr_t address; link_key_t key; uint8_t type; };

static uint32_t tag(void) {
    uint32_t i = 0;
    while (pad_mode_at(i) && pad_mode_at(i) != mode) i++;
    return 'P' << 24 | 'A' << 16 | 'D' << 8 | i;
}

static bool load(struct host *h) {
    const btstack_tlv_t *tlv;
    void *context;
    btstack_tlv_get_instance(&tlv, &context);
    return mode && tlv && tlv->get_tag(context, tag(), (uint8_t *)h, sizeof *h) == sizeof *h;
}

static void forget(void) {
    const btstack_tlv_t *tlv;
    void *context;
    btstack_tlv_get_instance(&tlv, &context);
    if (mode && tlv) tlv->delete_tag(context, tag());
}

static void db_nothing(void) {}
static void db_set_local(bd_addr_t address) { (void)address; }

static int db_get(bd_addr_t address, link_key_t key, link_key_type_t *type) {
    struct host h;
    if (!load(&h) || bd_addr_cmp(address, h.address) != 0) return 0;
    memcpy(key, h.key, sizeof h.key);
    *type = (link_key_type_t)h.type;
    return 1;
}

static void db_put(bd_addr_t address, link_key_t key, link_key_type_t type) {
    struct host h = {.type = (uint8_t)type};
    const btstack_tlv_t *tlv;
    void *context;
    btstack_tlv_get_instance(&tlv, &context);
    memcpy(h.address, address, sizeof h.address);
    memcpy(h.key, key, sizeof h.key);
    if (mode && tlv) tlv->store_tag(context, tag(), (const uint8_t *)&h, sizeof h);
}

static void db_delete(bd_addr_t address) {
    struct host h;
    if (load(&h) && bd_addr_cmp(address, h.address) == 0) forget();
}

static int db_iterate(btstack_link_key_iterator_t *it) { (void)it; return 0; }
static int db_iterate_next(btstack_link_key_iterator_t *it, bd_addr_t a, link_key_t k, link_key_type_t *t) {
    (void)it; (void)a; (void)k; (void)t;
    return 0;
}
static void db_iterate_done(btstack_link_key_iterator_t *it) { (void)it; }

static const btstack_link_key_db_t db = {
    db_nothing, db_set_local, db_nothing, db_get, db_put, db_delete, db_iterate, db_iterate_next, db_iterate_done,
};

// ---- What the host asks ----

static void deliver(const uint8_t *p, size_t len) {
    if (mode->out == NULL || len == 0) return;
    mode->out(p, len);
    bt_driver_on_out();
}

static int on_get(uint16_t cid, hid_report_type_t type, uint16_t id, int *size, uint8_t *out) {
    (void)cid;
    size_t len;
    const uint8_t *report = type == HID_REPORT_TYPE_FEATURE && mode->feature ? mode->feature((uint8_t)id, &len) : NULL;
    if (report == NULL) return 2;
    *size = (int)len - 1;
    memcpy(out, report + 1, len - 1);
    return 1;
}

static void on_set(uint16_t cid, hid_report_type_t type, int size, uint8_t *report) {
    (void)cid;
    if (type == HID_REPORT_TYPE_OUTPUT) deliver(report, (size_t)size);
}

static void on_data(uint16_t cid, hid_report_type_t type, uint16_t id, int size, uint8_t *report) {
    (void)cid;
    uint8_t p[PAD_PACKET_MAX];
    if (type != HID_REPORT_TYPE_OUTPUT || size < 0 || (size_t)size >= sizeof p) return;
    p[0] = (uint8_t)id;
    memcpy(p + 1, report, (size_t)size);
    deliver(p, (size_t)size + 1);
}

// ---- The connection ----

static bool on(void) {
    return mode != NULL && hci_get_state() == HCI_STATE_WORKING;
}

static void show(void) {
    if (!on()) return;
    struct host h;
    bool known = load(&h);
    gap_connectable_control(plugged);
    gap_discoverable_control(plugged && !known);
}

static void on_event(uint8_t type, uint16_t channel, uint8_t *e, uint16_t size) {
    (void)channel;
    (void)size;
    if (type != HCI_EVENT_PACKET) return;
    if (hci_event_packet_get_type(e) == BTSTACK_EVENT_STATE) {
        if (btstack_event_state_get_state(e) == HCI_STATE_WORKING) show();
        return;
    }
    if (hci_event_packet_get_type(e) != HCI_EVENT_HID_META) return;
    switch (hci_event_hid_meta_get_subevent_code(e)) {
        case HID_SUBEVENT_CONNECTION_OPENED:
            calling = false;
            if (hid_subevent_connection_opened_get_status(e) != 0) break;
            hid_cid = hid_subevent_connection_opened_get_hid_cid(e);
            link = hid_subevent_connection_opened_get_con_handle(e);
            packet_len = 0;
            bt_driver_on_connect();
            show();
            break;
        case HID_SUBEVENT_CONNECTION_CLOSED:
            hid_cid = 0;
            calling = false;
            next_call = time_us_64() + RETRY_US;
            break;
        case HID_SUBEVENT_CAN_SEND_NOW:
            if (packet_len != 0) hid_device_send_interrupt_message(hid_cid, packet, (uint16_t)packet_len);
            packet_len = 0;
            break;
    }
}

static void become(const struct pad_mode *m) {
    mode = m;
    hid_cid = 0;
    calling = false;
    packet_len = 0;
    next_call = 0;
    if (registered) {
        sdp_unregister_service(sdp_get_service_record_handle(hid_record));
        sdp_unregister_service(sdp_get_service_record_handle(id_record));
        l2cap_unregister_service(PSM_HID_CONTROL);
        l2cap_unregister_service(PSM_HID_INTERRUPT);
        hid_device_deinit();
        registered = false;
    }
    if (m == NULL) return;

    const struct pad_bluetooth *bt = m->bluetooth;
    memset(hid_record, 0, sizeof hid_record);
    hid_create_sdp_record(hid_record, sdp_create_service_record_handle(), &(const hid_sdp_record_t){
        .hid_device_subclass = GAMEPAD_CLASS & 0xff,
        .hid_country_code = 33,
        .hid_virtual_cable = 1,
        .hid_remote_wake = 1,
        .hid_reconnect_initiate = 1,
        .hid_normally_connectable = true,
        .hid_ssr_host_max_latency = 0xffff,
        .hid_ssr_host_min_timeout = 0xffff,
        .hid_supervision_timeout = 3200,
        .hid_descriptor = m->report_desc,
        .hid_descriptor_size = m->report_desc_len,
        .device_name = m->product,
    });
    sdp_register_service(hid_record);
    memset(id_record, 0, sizeof id_record);
    device_id_create_sdp_record(id_record, sdp_create_service_record_handle(), DEVICE_ID_VENDOR_ID_SOURCE_USB,
                                bt->vid, bt->pid, bt->version);
    sdp_register_service(id_record);

    hid_device_init(false, m->report_desc_len, m->report_desc);
    hid_device_accept_truncated_hid_reports(true);
    hid_device_register_packet_handler(on_event);
    hid_device_register_report_request_callback(on_get);
    hid_device_register_set_report_callback(on_set);
    hid_device_register_report_data_callback(on_data);
    registered = true;
    gap_set_local_name(m->product);

    hci_power_control(HCI_POWER_ON);
    // After opening the radio, which sets the board's own address, and before the start-up sends it.
    bd_addr_t address;
    cyw43_hal_get_mac(CYW43_HAL_MAC_WLAN0, address);
    address[BD_ADDR_LEN - 1] = (uint8_t)(address[BD_ADDR_LEN - 1] + 0x10 + (tag() & 0x0f));
    hci_set_bd_addr(address);
}

void bt_driver_init(void) {
    static btstack_packet_callback_registration_t events;
    l2cap_init();
    sdp_init();
    hci_set_link_key_db(&db);
    gap_set_security_level(LEVEL_2);
    gap_set_class_of_device(GAMEPAD_CLASS);
    // No sniff mode: the host asks for it on a quiet link, and then a button waits for the next slot.
    gap_set_default_link_policy_settings(LM_LINK_POLICY_ENABLE_ROLE_SWITCH);
    gap_ssp_set_io_capability(SSP_IO_CAPABILITY_NO_INPUT_NO_OUTPUT);
    gap_ssp_set_auto_accept(1);  // off by default, and then the host's pairing never ends
    events.callback = on_event;
    hci_add_event_handler(&events);
}

void bt_driver_use(const struct pad_mode *m) {
    wanted = m;
}

void bt_driver_poll(void) {
    if (wanted != mode) {
        HCI_STATE state = hci_get_state();
        if (state == HCI_STATE_OFF) become(wanted);
        else if (state == HCI_STATE_WORKING) hci_power_control(HCI_POWER_OFF);
        return;
    }
    struct host h;
    if (!on() || !plugged || hid_cid != 0 || calling || time_us_64() < next_call || !load(&h)) return;
    next_call = time_us_64() + RETRY_US;
    uint16_t cid;
    calling = hid_device_connect(h.address, &cid) == ERROR_CODE_SUCCESS;
}

void bt_driver_plug(bool p) {
    plugged = p;
    next_call = 0;
    show();
    if (!p && hid_cid != 0) gap_disconnect(link);
}

void bt_driver_pair(void) {
    forget();
    if (hid_cid != 0) gap_disconnect(link);
    show();
}

const char *bt_driver_status(void) {
    struct host h;
    if (wanted != mode || !on()) return "waiting";
    return hid_cid != 0 ? "ready" : load(&h) ? "waiting" : "pairing";
}

bool bt_driver_ready(void) {
    return wanted == mode && on() && hid_cid != 0 && packet_len == 0;
}

bool bt_driver_send(const uint8_t *p, size_t len) {
    if (!bt_driver_ready()) return false;
    if (len > mode->bluetooth->longest) len = mode->bluetooth->longest;
    packet[0] = 0xa1;  // an input report
    memcpy(packet + 1, p, len);
    packet_len = len + 1;
    hid_device_request_can_send_now_event(hid_cid);
    return true;
}
