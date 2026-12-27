# Embedded by apelink -S. Run the packaged loader once, bypassing the
# default shared .ape cache and first-run compilation on Apple Silicon.
file=$0
[ -f "$file" ] || file=$(command -v "$file") || exit 126
host=$(/usr/bin/uname -sm) || exit 126
case "$host" in
  'Darwin arm64')   @darwin-arm64_loader_position@ ;;
  'Darwin x86_64')  @darwin-x86_64_loader_position@ ;;
  'Linux aarch64')  @linux-arm64_loader_position@ ;;
  'Linux x86_64')   @linux-x86_64_loader_position@ ;;
  *) echo "Banda has no loader for $host" >&2; exit 126 ;;
esac
[ -k /tmp ] || { echo 'Banda requires a sticky /tmp' >&2; exit 126; }
dir=$(/usr/bin/mktemp -d /tmp/banda-ape.XXXXXXXXXX) || exit 126
trap '/bin/rm -f "$dir/ape"; /bin/rmdir "$dir"' 0
/bin/dd if="$file" of="$dir/ape" bs="$len" skip="$block" count=1 2>/dev/null &&
  /bin/chmod 500 "$dir/ape" || exit 126
"$dir/ape" "$file" "$@"
exit $?
