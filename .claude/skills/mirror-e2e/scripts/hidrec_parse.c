#include "hidrec_parse.h"

int hidrec_feature_ids(const unsigned char *rd, int len, unsigned char *ids) {
    unsigned char seen[256] = {0};
    int n = 0, report_id = 0;
    for (int i = 0; i < len;) {
        unsigned char prefix = rd[i];
        if (prefix == 0xfe) {  // long item: size byte, tag byte, data
            if (i + 1 >= len) {
                break;
            }
            i += 3 + rd[i + 1];
            continue;
        }
        int size = (prefix & 3) == 3 ? 4 : (prefix & 3);
        if (i + 1 + size > len) {
            break;
        }
        unsigned char tag = prefix & 0xfc;
        if (tag == 0x84 && size >= 1) {  // Report ID
            report_id = rd[i + 1];
        } else if (tag == 0xb0 && !seen[report_id]) {  // Feature
            seen[report_id] = 1;
            ids[n++] = (unsigned char)report_id;
        }
        i += 1 + size;
    }
    return n;
}
