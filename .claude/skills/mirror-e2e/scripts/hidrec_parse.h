#ifndef HIDREC_PARSE_H
#define HIDREC_PARSE_H

/**
 * The feature report ids a HID report descriptor declares, each once, in the order they first appear,
 * into `ids` (room for 256). A descriptor without Report ID items has one feature report, id 0.
 * Returns how many.
 */
int hidrec_feature_ids(const unsigned char *rd, int len, unsigned char *ids);

#endif
