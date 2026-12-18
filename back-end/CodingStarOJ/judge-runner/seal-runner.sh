set -eu
# Restrict other world-writable locations in the toolchain, including /go.
find / -xdev ! -type l -perm -0002 ! -path /tmp ! -path /work -exec chmod o-w {} +
chmod 1777 /tmp /work
test -z "$(find / -xdev ! -type l \( -user runner -o -group runner \) -print)"
