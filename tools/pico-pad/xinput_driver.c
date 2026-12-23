#include "xinput_driver.h"

#include "device/usbd_pvt.h"
#include "tusb.h"

static uint8_t ep_in, ep_out;  // 0 while the interface is not open
static uint8_t in_buf[XINPUT_REPORT_LEN];
static uint8_t out_buf[XINPUT_EP_SIZE];

static void driver_init(void) {
    ep_in = ep_out = 0;
}

static void driver_reset(uint8_t rhport) {
    (void)rhport;
    ep_in = ep_out = 0;
}

static uint16_t driver_open(uint8_t rhport, tusb_desc_interface_t const *itf, uint16_t max_len) {
    TU_VERIFY(itf->bInterfaceClass == 0xff && itf->bInterfaceSubClass == 0x5d && itf->bInterfaceProtocol == 0x01, 0);

    uint8_t const *start = (uint8_t const *)itf;
    uint8_t const *desc = start;
    uint16_t used = 0;
    uint8_t in = 0, out = 0;
    for (uint8_t left = itf->bNumEndpoints; left > 0;) {
        used = (uint16_t)(used + tu_desc_len(desc));
        TU_VERIFY(used < max_len, 0);
        desc = start + used;
        if (tu_desc_type(desc) != TUSB_DESC_ENDPOINT) continue;
        tusb_desc_endpoint_t const *ep = (tusb_desc_endpoint_t const *)desc;
        TU_ASSERT(usbd_edpt_open(rhport, ep), 0);
        if (tu_edpt_dir(ep->bEndpointAddress) == TUSB_DIR_IN) in = ep->bEndpointAddress;
        else out = ep->bEndpointAddress;
        left--;
    }
    used = (uint16_t)(used + tu_desc_len(desc));
    ep_in = in;
    ep_out = out;
    TU_ASSERT(usbd_edpt_xfer(rhport, ep_out, out_buf, sizeof out_buf), 0);
    return used;
}

// Stalls every vendor request, `c1 01` included: hosts read them at start and go on without an answer.
static bool driver_control(uint8_t rhport, uint8_t stage, tusb_control_request_t const *request) {
    (void)rhport;
    (void)stage;
    (void)request;
    return false;
}

static bool driver_xfer(uint8_t rhport, uint8_t ep_addr, xfer_result_t result, uint32_t len) {
    if (ep_addr != ep_out) return true;
    uint8_t strong, weak;
    if (result == XFER_RESULT_SUCCESS && xinput_parse_rumble(out_buf, len, &strong, &weak)) {
        xinput_on_rumble(strong, weak);
    }
    return usbd_edpt_xfer(rhport, ep_out, out_buf, sizeof out_buf);
}

static usbd_class_driver_t const driver = {
    .name = "XINPUT",
    .init = driver_init,
    .reset = driver_reset,
    .open = driver_open,
    .control_xfer_cb = driver_control,
    .xfer_cb = driver_xfer,
};

usbd_class_driver_t const *usbd_app_driver_get_cb(uint8_t *count) {
    *count = 1;
    return &driver;
}

bool xinput_send(const struct xinput_state *s) {
    if (!tud_ready() || ep_in == 0 || !usbd_edpt_claim(0, ep_in)) return false;
    xinput_encode(s, in_buf);
    return usbd_edpt_xfer(0, ep_in, in_buf, sizeof in_buf);
}
