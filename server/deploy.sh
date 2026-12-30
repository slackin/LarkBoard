#!/bin/sh
# Deploy LarkBoard Cloud to the home router (router.int.pugbot.net, 10.42.1.1): the gateway, the
# prompts exported from the app, the OpenRC service and the Apache site. Safe to re-run.
#
# The public name larkboard.slack.pugbot.net is a CNAME to slack.pugbot.net (the record that follows
# the home IP) in the pugbot.net zone on 10.10.0.4. The router's Shorewall already accepts 443 from
# the internet; nothing else is opened. Ollama on Blue AI (10.42.1.53:11434) stays LAN-only.
set -eu
cd "$(dirname "$0")/.."
HOST=root@10.42.1.1
DEST=/opt/larkboard-cloud

./gradlew -q :app:testDebugUnitTest --tests dev.lark.keyboard.CloudPromptExport
test -s app/build/cloud/prompts.json
# Other languages' (styles named PT_..., ES_...) come from their branches, whose CloudPromptExport writes
# server/prompts-XX.json; keep every branch's copies the same, so that deploying from any leaves all in place.
python3 - <<'PY'
import glob, json
path = "app/build/cloud/prompts.json"
prompts = json.load(open(path, encoding="utf-8"))
for other in sorted(glob.glob("server/prompts-*.json")): prompts |= json.load(open(other, encoding="utf-8"))
json.dump(prompts, open(path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print(len(prompts), "styles")
PY

ssh "$HOST" "id larkboard >/dev/null 2>&1 || useradd --system --no-create-home --home-dir $DEST --shell /sbin/nologin larkboard; install -d -m 755 $DEST"
scp -q server/gateway.py server/feedback.py server/stats.py server/stats.html app/build/cloud/prompts.json "$HOST:$DEST/"
scp -q server/larkboard-cloud.initd "$HOST:/etc/init.d/larkboard-cloud"
scp -q server/larkboard-cloud.logrotate "$HOST:/etc/logrotate.d/larkboard-cloud"
# The settings file is only installed the first time: the model may have been changed on the router.
ssh "$HOST" "test -e /etc/conf.d/larkboard-cloud" || scp -q server/larkboard-cloud.confd "$HOST:/etc/conf.d/larkboard-cloud"
scp -q server/larkboard_cloud.conf "$HOST:/etc/apache2/vhosts.d/larkboard_cloud.conf"
ssh "$HOST" "set -e
  chmod 644 $DEST/gateway.py $DEST/feedback.py $DEST/stats.py $DEST/stats.html $DEST/prompts.json /etc/logrotate.d/larkboard-cloud /etc/apache2/vhosts.d/larkboard_cloud.conf
  chmod 755 /etc/init.d/larkboard-cloud
  rc-update add larkboard-cloud default >/dev/null 2>&1 || true
  rc-service larkboard-cloud restart
  apache2ctl configtest
  rc-service apache2 reload"
sleep 2
curl -s -m 10 https://larkboard.slack.pugbot.net/v1/health; echo
