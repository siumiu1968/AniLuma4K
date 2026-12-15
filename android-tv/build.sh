set -euo pipefail
mkdir -p classes dex deps
# A throwaway lab signature. It cannot sign updates to a production app.
if [[ ! -f deps/lab-debug.jks ]]; then
    keytool -genkeypair -keystore deps/lab-debug.jks -storepass android -keypass android -alias androiddebugkey \
        -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 3650 >/dev/null
fi
rm -f classes/org/aulama/lab/hdrprobe/*.class dex/*.dex
javac -g:none -source 8 -target 8 -bootclasspath "$JAR" -classpath "$BT/core-lambda-stubs.jar" -encoding UTF-8 -d classes *.java
"$BT"/d8 --min-api 31 --lib "$JAR" --output dex classes/org/aulama/lab/hdrprobe/*.class
"$BT"/aapt2 link --manifest AndroidManifest.xml -I "$JAR" -0 mp4 -0 jpg -A assets -o base.apk
(cd dex; zip -q -0 ../base.apk classes.dex)
if [ -d lib ]; then zip -qr -0 base.apk lib/; fi
"$BT"/zipalign -P 16 -f 4 base.apk aligned.apk
"$BT"/apksigner sign --ks deps/lab-debug.jks --ks-pass pass:android --out lab.apk aligned.apk
"$BT"/apksigner verify lab.apk
ls -lh lab.apk
