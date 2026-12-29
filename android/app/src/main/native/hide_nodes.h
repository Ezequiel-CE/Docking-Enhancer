// Hiding a controller's /dev/input node from the Android framework, and giving it back.
//
// Two platform details make this work: an open file descriptor outlives unlink(), so deleting the
// node cuts the framework off without costing the daemon its input stream; and Android's EventHub
// watches /dev/input with inotify, so it drops a device the moment its entry vanishes.
#ifndef HIDE_NODES_H
#define HIDE_NODES_H

#include <sys/types.h>

// Nodes hidden from the Android framework for the lifetime of one mirror (the external controller's
// firmware quirk twin). See hide_node / restore_hidden_nodes.
#define MAX_HIDE_NODES 8
struct hidden_node {
    char path[256];
    dev_t rdev;  // device number captured before unlink, used to recreate the node on exit
    int active;  // 1 once we successfully unlinked it (so restore should recreate it)
    // The handheld's twin vendor (the target's) when this node was hidden; 0 when unknown, e.g. a
    // state file from an older daemon. Lets restore tell whether the firmware twinned the pad since.
    unsigned short twin_vendor;
};

// How many nodes are still hidden, i.e. still owed a restore. Drives whether the hidden-state file
// is kept for a later --heal or dropped as fully settled.
int count_active_hidden(const struct hidden_node *nodes, int count);

// Unlink a /dev/input node so the framework drops it, WITHOUT disturbing any process holding an open
// fd on it. Refuses to unlink anything whose EVIOCGID vendor is not `expected_vendor`: event numbers
// are recycled across reconnects, so a path resolved a moment ago may point at a different device by
// the time we act on it. The caller owns that policy — this module does not know one vendor from
// another.
//
// `own_rdev`, when non-zero, is the device the daemon itself has open and grabbed (its source). A node
// with that exact device number passes regardless of vendor: identity is proven by the device number,
// which is stronger than a vendor match. That is how an external pad the firmware did NOT republish
// (so it keeps its real vendor) still gets hidden while it is the one being mirrored.
//
// `target_rdev`, when non-zero, is the device the daemon writes to. It is always refused: it carries
// the expected vendor by definition, and hiding it would take the built-in pad away from the games.
// An `expected_vendor` of 0 means "unknown" and lets only the own source through.
// The whole hidden set and the file it is recorded in (NULL for none). hide_node records a node there
// before taking it away, so no crash in between leaves one hidden that no heal knows about.
struct hidden_record {
    const char *path;
    const struct hidden_node *nodes;
    int count;
};

void hide_node(const char *path, struct hidden_node *slot, unsigned short expected_vendor, dev_t own_rdev,
               dev_t target_rdev, const struct hidden_record *record);

// The slot to record a node hidden after the start in: the one already naming `path`, else one that is
// settled or never took, else a new one (advancing `count`). -1 when all are owed a restore.
int hide_slot_for(const struct hidden_node *nodes, int *count, const char *path);

// Make a character node for input device `rdev` at `path`, labelled like a real /dev/input node
// (root:input, 0666, u:object_r:input_device:s0). Returns 0 once the node exists, -1 otherwise.
int make_input_node(const char *path, dev_t rdev);

/**
 * Open an input device by its number, for one whose /dev entry the firmware deleted: through a node made
 * at `path` and unlinked again. -1 with errno set. `path` must be in /dev: EventHub would list a node in
 * /dev/input, and /data is mounted nodev.
 */
int open_input_device(const char *path, dev_t rdev, int flags);

// Recreate the nodes hidden by hide_node so the framework re-enumerates them when the mirror stops.
void restore_hidden_nodes(struct hidden_node *nodes, int count);

// The device the mirror writes to, as its record names it: a crashed run may have left a button down there.
struct recorded_target {
    char path[64];
    unsigned vendor, product;
};

// Name it in every record written from here on.
void record_target(const char *path, unsigned vendor, unsigned product);

// The one a record names. 0, or -1 when it names none.
int read_recorded_target(const char *state_path, struct recorded_target *out);

// Persist which nodes are hidden (path + device number) so a crashed session can be healed later.
int write_hidden_state(const char *path, const struct hidden_node *nodes, int count);

// Restore nodes recorded by a previous session that never got to clean up, then drop the record.
void restore_from_state_file(const char *path);

#endif  // HIDE_NODES_H
