mkdir -p /tmp/img; cd /tmp/img; f(){ ffmpeg -loglevel error -y -f lavfi -i "$1" $2 "$3"; }
f testsrc2=s=600x900 "-frames:v 1" ok.jpg; f testsrc2=s=6000x9000 "-frames:v 1" huge.jpg; f testsrc2=s=12000x60 "-frames:v 1" wide.jpg; f testsrc2=s=60x12000 "-frames:v 1" tall.jpg
f testsrc2=s=2x2 "-frames:v 1" tiny.jpg; f testsrc2=s=600x900 "-frames:v 1" big.png; f testsrc2=s=600x900 "-frames:v 1" pic.webp; f testsrc2=s=300x450:r=10 "-t 1" anim.gif; f testsrc2=s=600x900 "-frames:v 1 -pix_fmt rgb48be" deep.png
head -c 9000 ok.jpg > cut.jpg; : > empty.jpg; printf '<html>no</html>' > page.html; head -c 40000 /dev/urandom > junk.jpg; (head -c 300 ok.jpg; head -c 40000 /dev/urandom) > damaged.jpg; printf '<svg xmlns="http://www.w3.org/2000/svg" width="9" height="9"/>' > v.svg; ls -la
