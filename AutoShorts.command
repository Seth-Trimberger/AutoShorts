#!/bin/zsh
set -eu
cd "${0:A:h}"
export PATH="$PATH:/opt/homebrew/bin:/usr/local/bin"
base='http://127.0.0.1:8080'
jar=output/studio/AutoShorts.jar
if [[ ! -f $jar ]]; then
  print 'Build AutoShorts first with ./scripts/studio.'
  exit 1
fi
studio_ready() {
  /usr/bin/curl -fs --noproxy '*' --max-time 2 "$base/api/accounts" | /usr/bin/grep -q '"elevenLabs"'
}
if studio_ready; then
  /usr/bin/open "$base/#elevenlabs"
  exit 0
fi
print 'Starting AutoShorts. Keep this window open while using Studio. Press Control-C to stop.'
(
  for attempt in {1..60}; do
    /bin/sleep 1
    if studio_ready; then
      /usr/bin/open "$base/#elevenlabs"
      exit 0
    fi
  done
  print "If Studio is password protected, open $base/#elevenlabs to sign in."
) &
exec /usr/bin/java -jar "$jar" --spring.profiles.active=studio --server.address=127.0.0.1 --server.port=8080
