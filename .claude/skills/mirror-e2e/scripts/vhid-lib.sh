# Shared by pads.sh and app.sh: finding a virtual pad's nodes in /proc/bus/input/devices.

# The event node of the input device whose /proc/bus/input/devices block has a line matching $1.
node_for() {
    awk -v want="$1" '
        /^I:/ { block = ""; hit = 0 }
        index($0, want) { hit = 1 }
        /^H:/ { if (hit && match($0, /event[0-9]+/)) { print "/dev/input/" substr($0, RSTART, RLENGTH); exit } }
    ' /proc/bus/input/devices
}

# The firmware's twin of a pad: vendor 2020, product 0111, the pad's own name.
twin_node() {
    awk -v name="N: Name=\"$1\"" '
        /^I:/ { twin = ($0 ~ /Vendor=2020 Product=0111/) }
        $0 == name { named = twin }
        /^H:/ { if (named && match($0, /event[0-9]+/)) { print "/dev/input/" substr($0, RSTART, RLENGTH); exit } named = 0 }
    ' /proc/bus/input/devices
}
