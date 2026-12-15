# Some TV launchers decode animated wallpaper. Permit only a single AVC
# decoder owned by the currently resumed home app with no playing session.
# Do not close, stop or change any other application.
launcher_only(){
    local component owner active clients
    component=$(tv shell 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME|tail -1' |tr -d '\r') ||return 1
    [[ "$component" =~ ^[A-Za-z0-9._]+/[A-Za-z0-9._]+$ ]] ||return 1
    owner=$(tv shell "pidof ${component%%/*}"|tr -d '\r') ||return 1
    [[ "$owner" =~ ^[0-9]+$ ]] ||return 1
    active=$(tv shell 'dumpsys activity activities|grep topResumedActivity|head -1;dumpsys media_session |grep "PlaybackState {state=PLAYING" |head -1')
    [[ "$active" == *" $component "* && "$active" != *PLAYING* ]] ||return 1
    clients=$(tv shell 'dumpsys media.resource_manager|grep -B4 -i "Name: .*video"'|tr -d '\r')
    [[ $(grep -ci 'Name: .*video' <<<"$clients") = 1 && "$clients" == *'.avc.decoder'* ]] &&
      [[ $(awk '/Pid:/{print $2}' <<<"$clients") = "$owner" ]]
}
