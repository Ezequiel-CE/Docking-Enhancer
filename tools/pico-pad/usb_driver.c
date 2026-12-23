#include "usb_driver.h"

#include <string.h>

#include "class/hid/hid.h"
#include "device/usbd_pvt.h"
#include "tusb.h"

static const struct pad_mode *mode;
static uint8_t ep_in, ep_out;  // 0 while the interface is not open, or has no such endpoint
static uint8_t in_buf[PAD_USB_MAX];
static uint8_t out_buf[PAD_USB_MAX];
static uint8_t control_buf[PAD_USB_MAX];

void usb_driver_use(const struct pad_mode *m) {
    mode = m;
}

static void driver_init(void) {
    ep_in = ep_out = 0;
}

static void driver_reset(uint8_t rhport) {
    (void)rhport;
    ep_in = ep_out = 0;
}

static uint16_t driver_open(uint8_t rhport, tusb_desc_interface_t const *itf, uint16_t max_len) {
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
    if (ep_out != 0) TU_ASSERT(usbd_edpt_xfer(rhport, ep_out, out_buf, sizeof out_buf), 0);
    return used;
}

static void deliver(uint8_t const *p, size_t len) {
    if (mode->out == NULL) return;
    mode->out(p, len);
    usb_driver_on_out();
}

static bool get_report(uint8_t rhport, tusb_control_request_t const *request) {
    TU_VERIFY(tu_u16_high(request->wValue) == HID_REPORT_TYPE_FEATURE && mode->feature != NULL);
    size_t len;
    uint8_t const *report = mode->feature(tu_u16_low(request->wValue), &len);
    TU_VERIFY(report != NULL);
    return tud_control_xfer(rhport, request, (void *)(uintptr_t)report, (uint16_t)len);
}

// Refusing a request stalls it, as real pads do with the ones they do not know.
static bool driver_control(uint8_t rhport, uint8_t stage, tusb_control_request_t const *request) {
    if (mode->report_desc == NULL) return false;  // the vendor pads answer none
    bool setup = stage == CONTROL_STAGE_SETUP;
    if (request->bmRequestType_bit.type == TUSB_REQ_TYPE_STANDARD) {
        TU_VERIFY(request->bRequest == TUSB_REQ_GET_DESCRIPTOR && tu_u16_high(request->wValue) == HID_DESC_TYPE_REPORT);
        return !setup || tud_control_xfer(rhport, request, (void *)(uintptr_t)mode->report_desc, mode->report_desc_len);
    }
    TU_VERIFY(request->bmRequestType_bit.type == TUSB_REQ_TYPE_CLASS);
    switch (request->bRequest) {
        case HID_REQ_CONTROL_GET_REPORT:
            return !setup || get_report(rhport, request);
        case HID_REQ_CONTROL_SET_REPORT:
            if (setup) {
                TU_VERIFY(request->wLength <= sizeof control_buf);
                return tud_control_xfer(rhport, request, control_buf, request->wLength);
            }
            if (stage == CONTROL_STAGE_ACK && tu_u16_high(request->wValue) == HID_REPORT_TYPE_OUTPUT) {
                deliver(control_buf, request->wLength);
            }
            return true;
        case HID_REQ_CONTROL_SET_IDLE:
            return !setup || tud_control_status(rhport, request);
        default:
            return false;
    }
}

static bool driver_xfer(uint8_t rhport, uint8_t ep_addr, xfer_result_t result, uint32_t len) {
    if (ep_addr != ep_out) return true;
    if (result == XFER_RESULT_SUCCESS) deliver(out_buf, len);
    return usbd_edpt_xfer(rhport, ep_out, out_buf, sizeof out_buf);
}

static usbd_class_driver_t const driver = {
    .name = "PAD",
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

bool usb_driver_ready(void) {
    return tud_ready() && ep_in != 0 && !usbd_edpt_busy(0, ep_in);
}

bool usb_driver_send(const uint8_t *p, size_t len) {
    if (len > sizeof in_buf || !usb_driver_ready() || !usbd_edpt_claim(0, ep_in)) return false;
    memcpy(in_buf, p, len);
    return usbd_edpt_xfer(0, ep_in, in_buf, (uint16_t)len);
}
