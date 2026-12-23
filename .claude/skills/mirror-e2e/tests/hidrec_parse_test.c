// Host test for hidrec_parse: cc -I../scripts hidrec_parse_test.c ../scripts/hidrec_parse.c && ./a.out
#include <stdio.h>
#include <string.h>

#include "hidrec_parse.h"

static int failed;
#define CHECK(c) do { if (!(c)) { printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #c); failed++; } } while (0)

static void a_descriptor_without_features_declares_none(void) {
    // E2E Generic Pad: input items only.
    const unsigned char rd[] = {0x05, 0x01, 0x09, 0x05, 0xa1, 0x01, 0x05, 0x09, 0x19, 0x01, 0x29, 0x10,
                                0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x10, 0x81, 0x02, 0xc0};
    unsigned char ids[256];
    CHECK(hidrec_feature_ids(rd, sizeof(rd), ids) == 0);
}

static void each_feature_id_is_listed_once_in_order(void) {
    // Report 0x01 input; features 0x02, 0xa3, then 0x02 again under another usage.
    const unsigned char rd[] = {
        0x85, 0x01, 0x09, 0x30, 0x75, 0x08, 0x95, 0x01, 0x81, 0x02,
        0x85, 0x02, 0x09, 0x24, 0x95, 0x24, 0xb1, 0x02,
        0x85, 0xa3, 0x09, 0x25, 0x95, 0x30, 0xb1, 0x02,
        0x85, 0x02, 0x09, 0x26, 0xb1, 0x02,
        0xc0};
    unsigned char ids[256];
    int n = hidrec_feature_ids(rd, sizeof(rd), ids);
    CHECK(n == 2);
    CHECK(ids[0] == 0x02 && ids[1] == 0xa3);
}

static void a_feature_without_report_ids_is_report_zero(void) {
    const unsigned char rd[] = {0x09, 0x01, 0x75, 0x08, 0x95, 0x02, 0xb1, 0x02, 0xc0};
    unsigned char ids[256];
    CHECK(hidrec_feature_ids(rd, sizeof(rd), ids) == 1);
    CHECK(ids[0] == 0x00);
}

static void long_items_and_four_byte_data_are_skipped_whole(void) {
    // A 4-byte Logical Maximum whose data holds 0xb1, a long item holding 0x85, then feature 0x05.
    const unsigned char rd[] = {0x27, 0xb1, 0x85, 0xb1, 0x85, 0xfe, 0x02, 0x00, 0x85, 0xb1,
                                0x85, 0x05, 0xb1, 0x02};
    unsigned char ids[256];
    int n = hidrec_feature_ids(rd, sizeof(rd), ids);
    CHECK(n == 1);
    CHECK(ids[0] == 0x05);
}

static void a_truncated_descriptor_stops_cleanly(void) {
    const unsigned char rd[] = {0x85, 0x07, 0xb1, 0x02, 0x26};  // last item lacks its 2 data bytes
    unsigned char ids[256];
    int n = hidrec_feature_ids(rd, sizeof(rd), ids);
    CHECK(n == 1 && ids[0] == 0x07);
}

int main(void) {
    a_descriptor_without_features_declares_none();
    each_feature_id_is_listed_once_in_order();
    a_feature_without_report_ids_is_report_zero();
    long_items_and_four_byte_data_are_skipped_whole();
    a_truncated_descriptor_stops_cleanly();
    printf("%s\n", failed ? "FAILED" : "ok");
    return failed != 0;
}
