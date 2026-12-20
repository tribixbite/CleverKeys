#!/data/data/com.termux/files/usr/bin/bash
# openpage.sh — open ONE new Chrome tab holding the test textarea page. Chrome blanks data: URLs
# sent by intent, so the intent only makes the tab; the URL is then typed into its omnibox and
# the "navigate" suggestion (not the search one) is tapped. Every input is focus-guarded.
P="adb -P 5038 -s 192.168.0.168:5555"
g() { $P shell dumpsys window | awk '/mCurrentFocus/' | rg -q 'com.android.chrome/' || { echo "ABORT focus"; exit 2; }; }
U='data:text/html,%3Cmeta%20name=viewport%20content=width=device-width%3E%3Cbody%20style=background:%23222%3E%3Cbutton%20style=font-size:22px%20onclick=t.value=%27%27%3Eclear%3C/button%3E%20%3Cbutton%20style=font-size:22px%20onclick=t.blur()%3Eblur%3C/button%3E%3Ctextarea%20id=t%20style=width:100%25%3Bheight:30vh%3Bfont-size:18px%20autocapitalize=off%3E%3C/textarea%3E'
$P shell "am start -a android.intent.action.VIEW -d 'data:text/html,ck-power' -n com.android.chrome/com.google.android.apps.chrome.Main --ez create_new_tab true" >/dev/null; sleep 3
g; $P shell input tap 450 245; sleep 1.5; g; $P shell "input text '$U'"; sleep 2
b=$($P shell 'uiautomator dump /sdcard/ck-ui.xml >/dev/null; cat /sdcard/ck-ui.xml; rm /sdcard/ck-ui.xml' | python3 -I -c "
import re,sys;x=sys.stdin.read()
for m in re.finditer(r'text=\"(data:text/html,&lt;meta[^\"]*)\" resource-id=\"com.android.chrome:id/line_1\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',x):
  print((int(m[2])+int(m[4]))//2, (int(m[3])+int(m[5]))//2); break")
[ -n "$b" ] || { echo "ABORT no navigate suggestion"; exit 3; }
g; $P shell input tap $b; sleep 2; echo "opened via suggestion at $b"
