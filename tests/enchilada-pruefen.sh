#!/bin/sh
# Checks of the OnePlus 6 runs (--modell enchilada) on the PC, without a phone: the jar against the fastboot service
# of the installer image running on the PC (lisbon-fastboot with TCP transport, enchilada-installer-oem,
# enchilada-einspielen, enchilada-gpt, lisbon-schreiben of the tuxling repo on a simulated /sys and /dev, root file
# system as a directory); the bootloader is tests/fake-fastboot.sh ("fastboot boot" switches to the installer image;
# a boot hook shows the partition linux once the table on the simulated LU has it, like the kernel after a restart).
# Cases: target slot (the newest Android stays, installation on slot b and again); installation on the stock table (set-active a, boot from RAM, GPT, erase userdata in the bootloader, second
# start, file system, rootfs, packages, settings, dtbo_a emptied, boot_a, slot b and firmware untouched); stock table
# without --android-gib (stopped in the bootloader); reinstallation keeping user data with backup of the old root file
# system; repair; refused: wrong product, boot image v2, installer image as --boot, new userdata size without
# --sauber; tuxling package (installation, wrong model, swapped or damaged parts); --firmware-kopieren (refused while slot a is bootable, needed when abl reports it unbootable, copies only
# the partitions that differ); pruefen.
# Input (environment): TUXLING (checkout of the tuxling repo with rootfs/devices/enchilada/installer).
set -eu
cd "$(dirname "$0")/.."
P=$PWD
W=$P/build/pruefen-enchilada
# parts cli, slots, gui: run at the same time, each in its own folder; an argument chooses one
if [ $# = 0 ]; then
	[ -f "$P/out/tuxling-installer.jar" ] || ./build.sh
	rm -rf "$W"; mkdir -p "$W"
	for t in cli slots gui; do (rc=0; "$P/tests/enchilada-pruefen.sh" $t > "$W/$t.txt" 2>&1 || rc=$?; echo $rc > "$W/$t.rc") & done
	wait
	cat "$W/cli.txt" "$W/slots.txt" "$W/gui.txt"
	[ "$(cat "$W/cli.rc" "$W/slots.rc" "$W/gui.rc" | tr -d '\n')" = 000 ]
	exit
fi
W=$W/$1
TUXLING=${TUXLING:?TUXLING: checkout of the tuxling image repository}
JAR=$P/out/tuxling-installer.jar
PATH=$PATH:/usr/sbin:/sbin
export PATH
I=$TUXLING/rootfs/devices/enchilada/installer
S=$TUXLING/rootfs/devices/lisbon/initramfs
[ -d "$I" ] || { echo "ERROR: $I missing (TUXLING=<tuxling repo with the enchilada installer>)"; exit 2; }
[ -f "$JAR" ] || ./build.sh
rm -rf "$W"
mkdir -p "$W/bin" "$W/klicker"
javac -encoding UTF-8 -cp "$JAR" -d "$W/klicker" test/tuxling/installer/pruef/Klicker.java
gcc -O2 -Wall -Wextra -Werror -pthread -o "$W/bin/lisbon-fastboot" "$S/src/lisbon-fastboot.c"
gcc -O2 -Wall -Wextra -Werror -o "$W/bin/enchilada-gpt" "$I/src/enchilada-gpt.c"
cp "$I/enchilada-installer-oem" "$I/enchilada-einspielen" "$TUXLING/rootfs/devices/lisbon/installer/lisbon-schreiben" \
	"$S/lisbon-slot" "$W/bin/"
cat > "$W/bin/blockdev" <<'STUBEOF'
#!/bin/sh
d=${2##*/}
case "$1" in
	--setro) echo 1 > "$ENCHILADA_SYS/class/block/$d/ro" ;;
	--setrw) echo 0 > "$ENCHILADA_SYS/class/block/$d/ro" ;;
	--flushbufs|--rereadpt) ;;
	*) exit 1 ;;
esac
STUBEOF
cat > "$W/bin/cryptpw" <<'STUBEOF'
#!/bin/sh
exec openssl passwd -6 "$3"
STUBEOF
chmod 755 "$W"/bin/*
python3 -I - "$W" "$JAR" "$P/tests/fake-fastboot.sh" "$TUXLING/build/tools/mkbootimg_v0.py" "$1" <<'PYEOF'
import atexit, hashlib, http.server, threading, io, json, os, re, shutil, socket, struct, subprocess, sys, tarfile, time, uuid, zipfile, zlib
W, JAR, FAKE, MKBOOT, TEIL = sys.argv[1:6]
ok = True
M = 1 << 20
BS = 4096
SER = "TEST0006"

def check(name, cond, info=""):
    global ok
    print("  %-70s %s" % (name, "ok" if cond else "ERROR " + str(info).strip().replace("\n", " | ")[-800:]))
    if not cond:
        ok = False

def sha(p, n=None):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        left = n if n is not None else os.path.getsize(p)
        while left > 0:
            b = f.read(min(left, 4 * M))
            if not b:
                break
            h.update(b); left -= len(b)
    return h.hexdigest()

class Telefon:
    """Simulated OnePlus 6: /sys, /dev (slot partitions on sde, persist + userdata on sda with a stock GPT),
    root file system directory, fastboot service of the installer image on TCP."""
    def __init__(self, name):
        self.w = os.path.join(W, name)
        shutil.rmtree(self.w, ignore_errors=True)
        os.makedirs(os.path.join(self.w, "sys/class/block")); os.makedirs(os.path.join(self.w, "dev"))
        os.makedirs(os.path.join(self.w, "fb"))
        self.devs = {}
        self.dev("sde", None, 0)
        i = 0
        for s in "ab":
            for p in ("boot", "dtbo", "abl", "modem", "xbl", "system", "vbmeta", "vendor"):
                i += 1
                f = self.dev("sde%d" % i, p + "_" + s, 4 * M if p in ("system", "vendor") else M)
                with open(f, "r+b") as x:
                    # firmware equal in both slots except abl; boot/dtbo/system differ per slot
                    seed = p + (s if p in ("abl", "boot", "dtbo", "system", "vbmeta") else "")
                    x.write(hashlib.sha256(seed.encode()).digest() * (M // 32))
        self.dev("sda", None, 0)
        self.dev("sda1", "persist", 32 * M); self.dev("sda2", "userdata", 64 * M)
        self.lu = os.path.join(self.w, "dev/sda")
        nb = (24 << 30) // BS
        with open(self.lu, "wb") as f:
            f.truncate(nb * BS)
            num, esz = 32, 128
            ent = bytearray(num * esz)
            for k, (n, s, l) in enumerate((("persist", 8, 8199), ("userdata", 8200, nb - 6))):
                t = uuid.UUID("1b81e7e6-f50d-419b-a739-2aeef8da3335" if n == "userdata" else "6c95e238-e343-4ba8-b489-8681ed22ad0b")
                struct.pack_into("<16s16sQQQ", ent, k * esz, t.bytes_le, uuid.uuid4().bytes_le, s, l, 0)
                ent[k * esz + 56:k * esz + 56 + 2 * len(n)] = n.encode("utf-16le")
            for my, alt, elba in ((1, nb - 1, 2), (nb - 1, 1, nb - 2)):
                h = bytearray(BS)
                struct.pack_into("<8sIIIIQQQQ16sQIII", h, 0, b"EFI PART", 0x10000, 92, 0, 0, my, alt, 6, nb - 6,
                                 uuid.uuid4().bytes_le, elba, num, esz, zlib.crc32(ent) & 0xffffffff)
                struct.pack_into("<I", h, 16, zlib.crc32(h[:92]) & 0xffffffff)
                f.seek(elba * BS); f.write(ent + bytes(BS - len(ent)))
                f.seek(my * BS); f.write(h)
        self.mp = os.path.join(self.w, "mnt")
        os.makedirs(self.mp)
        cmd = os.path.join(self.w, "cmdline")
        self.cmd = cmd
        self.modell("enchilada", "17819")
        self.env = dict(os.environ, PATH=os.path.join(W, "bin") + ":" + os.environ["PATH"],
                        ENCHILADA_SYS=os.path.join(self.w, "sys"), ENCHILADA_DEV=os.path.join(self.w, "dev"),
                        ENCHILADA_CMDLINE=cmd, ENCHILADA_TEST="1", ENCHILADA_MP=self.mp, ENCHILADA_GPT_BS=str(BS),
                        ENCHILADA_TEST_LOG=os.path.join(self.w, "neustart.log"),
                        LISBON_SYS=os.path.join(self.w, "sys"), LISBON_DEV=os.path.join(self.w, "dev"))
        s = socket.socket(); s.bind(("127.0.0.1", 0)); self.port = s.getsockname()[1]; s.close()
        self.proc = subprocess.Popen([os.path.join(W, "bin/lisbon-fastboot"), "-t", str(self.port), "-d",
                                      os.path.join(self.w, "fb"), "-h", os.path.join(W, "bin/enchilada-installer-oem"),
                                      "-s", SER, "-p", "enchilada", "-m", str(4 * M)], env=self.env,
                                     stdout=open(os.path.join(self.w, "fastboot.log"), "w"), stderr=subprocess.STDOUT)
        atexit.register(self.stop)
        for _ in range(100):
            if os.path.exists(os.path.join(self.w, "fb/bereit")):
                break
            time.sleep(0.05)
        # boot hook of the fake bootloader: after a restart the kernel shows the partition linux of the new table
        self.hook = os.path.join(self.w, "boot-hook")
        open(self.hook, "w").write("#!/bin/sh\nexec python3 -I %s/hook.py %s\n" % (W, self.w))
        os.chmod(self.hook, 0o755)

    def dev(self, d, p, n):
        pfad = os.path.join("devices", d) if p is None else os.path.join("devices", d[:3], d)
        os.makedirs(os.path.join(self.w, "sys", pfad))
        open(os.path.join(self.w, "sys", pfad, "ro"), "w").write("1\n")
        open(os.path.join(self.w, "sys", pfad, "size"), "w").write("%d\n" % (n // 512))
        open(os.path.join(self.w, "sys", pfad, "uevent"), "w").write("DEVNAME=%s\n" % d + ("PARTNAME=%s\n" % p if p else ""))
        os.symlink(os.path.join("../..", pfad), os.path.join(self.w, "sys/class/block", d))
        f = os.path.join(self.w, "dev", d)
        if p or not os.path.exists(f):
            with open(f, "wb") as x:
                x.truncate(n)
        if p:
            self.devs[p] = f
        return f

    def android(self, s, system, vendor=None, boot=None, footer=True):
        """Android on a slot: boot image with verified-boot footer, system and vendor with their property files."""
        for p, pfad, text in (("system", "system/build.prop", "ro.build.version.release=11\nro.build.version.security_patch=2021-11-01\n"
                               "ro.build.version.incremental=%s\n" % system),
                              ("vendor", "build.prop", "ro.vendor.build.version.incremental=%s\n" % (vendor or system))):
            d = os.path.join(self.w, "baum"); shutil.rmtree(d, ignore_errors=True)
            os.makedirs(os.path.dirname(os.path.join(d, pfad)))
            open(os.path.join(d, pfad), "w").write(text)
            subprocess.run(["mke2fs", "-q", "-F", "-t", "ext4", "-b", "4096", "-O", "^has_journal", "-d", d, self.devs[p + "_" + s]], check=True)
        b = boot or system
        img = os.path.join(self.w, "android.img")
        mkboot(img, "androidboot.hardware=qcom rootwait ro init=/init")
        x = bytearray(open(img, "rb").read()); struct.pack_into("<I", x, 44, 11 << 25 | 21 << 4 | 11)
        fp = ("OnePlus/OnePlus6/OnePlus6:11/RKQ1.201217.002/%s:user/release-keys" % b).encode()
        key, salt = b"com.android.build.boot.fingerprint", b"s" * 32
        def desc(tag, data):
            data += bytes(-len(data) % 8)
            return struct.pack(">QQ", tag, len(data)) + data
        ds = desc(2, struct.pack(">Q32sIIII60x", len(x), b"sha256", 4, 32, 32, 0) + b"boot" + salt + hashlib.sha256(salt + x).digest())
        ds += desc(0, struct.pack(">QQ", len(key), len(fp)) + key + b"\0" + fp + b"\0")
        h = bytearray(256); h[0:4] = b"AVB0"; struct.pack_into(">QQ", h, 12, 0, len(ds)); struct.pack_into(">QQ", h, 96, 0, len(ds))
        with open(self.devs["boot_" + s], "r+b") as f:
            f.write(bytes(M)); f.seek(0); f.write(x)
            if footer:
                o = (len(x) + 4095) // 4096 * 4096
                f.seek(o); f.write(h + ds); f.seek(M - 64); f.write(struct.pack(">4sIIQQQ28x", b"AVBf", 1, 0, len(x), o, 256 + len(ds)))

    def userdata(self):
        """ext4 as Android needs it, erased or something else"""
        with open(self.devs["userdata"], "rb") as f:
            d = f.read()
        return "ext4" if d[1080:1082] == b"\x53\xef" else "empty" if not d.strip(b"\0") else "other"

    def modell(self, codename, projekt):
        open(self.cmd, "w").write("console=null androidboot.slot_suffix=_a androidboot.serialno=%s androidboot.project_name=%s "
                                  "androidboot.project_codename=%s\n" % (SER, projekt, codename))

    def zeigen(self):
        r = subprocess.run([os.path.join(W, "bin/enchilada-gpt"), "--geraet", self.lu, "zeigen"], capture_output=True,
                           text=True, env=self.env)
        return dict(z.split("=", 1) for z in r.stdout.splitlines() if "=" in z)

    def all_ro(self):
        b = os.path.join(self.w, "sys/class/block")
        return all(open(os.path.join(b, d, "ro")).read().strip() == "1" for d in os.listdir(b))

    def stop(self):
        if self.proc.poll() is None:
            self.proc.terminate(); self.proc.wait()

open(os.path.join(W, "hook.py"), "w").write('''import os, re, subprocess, sys
w = sys.argv[1]
# abl passes the active slot to the kernel
s = re.search(r"^current-slot: ?_?([ab])", open(os.environ["FAKE_FB_VARS"]).read(), re.M).group(1)
c = open(os.path.join(w, "cmdline")).read()
open(os.path.join(w, "cmdline"), "w").write(re.sub("slot_suffix=_[ab]", "slot_suffix=_" + s, c))
z = subprocess.run([os.path.join(os.path.dirname(w), "bin/enchilada-gpt"), "--geraet", os.path.join(w, "dev/sda"), "zeigen"],
                   capture_output=True, text=True, env=dict(os.environ, ENCHILADA_GPT_BS="4096")).stdout
if "layout=linux" in z and not os.path.exists(os.path.join(w, "sys/class/block/sda3")):
    pfad = os.path.join("devices", "sda", "sda3")
    os.makedirs(os.path.join(w, "sys", pfad))
    open(os.path.join(w, "sys", pfad, "ro"), "w").write("1\\n")
    open(os.path.join(w, "sys", pfad, "size"), "w").write("16384\\n")
    open(os.path.join(w, "sys", pfad, "uevent"), "w").write("DEVNAME=sda3\\nPARTNAME=linux\\n")
    os.symlink(os.path.join("../..", pfad), os.path.join(w, "sys/class/block/sda3"))
    open(os.path.join(w, "dev/sda3"), "wb").truncate(8 << 20)
''')

def lauf(name, tel, zustand, vars_, args, stdin=""):
    log = os.path.join(W, name + ".fb")
    open(log, "w").close()
    zf = os.path.join(W, name + ".zustand"); open(zf, "w").write(zustand + "\n")
    vf = os.path.join(W, name + ".vars"); open(vf, "w").write(vars_)
    env = dict(os.environ, FAKE_FB_LOG=log, FAKE_FB_ZUSTAND=zf, FAKE_FB_VARS=vf, FAKE_FB_SERIAL=SER,
               FAKE_FB_PORT=str(tel.port if tel else 1), FAKE_FB_BOOT_HOOK=tel.hook if tel else "",
               FAKE_FB_BREAK=os.path.join(W, name + ".break"))
    r = subprocess.run(["java", "-Dtuxling.second=50", "-jar", JAR, "--model", "enchilada", "--fastboot", FAKE, "--work",
                        os.path.join(W, name + ".arbeit"), "--wait", "20", "--update-wait", "3"] + args, env=env, input=stdin,
                       capture_output=True, text=True, timeout=900)
    open(os.path.join(W, name + ".log"), "w").write(r.stdout + r.stderr)
    return r.returncode, r.stdout + r.stderr, open(log).read()

def lk_vars(aktiv="b", a_unbootable="no", linux=False, product="sdm845"):
    # format of abl on the OnePlus 6 (getvar all): "name:value", partition sizes "name: value"
    return ("unlocked:yes\nbattery-voltage:4314\nversion-bootloader:\nvariant:SDM UFS\ncurrent-slot:%s\n"
            "slot-retry-count:b:7\nslot-unbootable:b:no\nslot-successful:b:yes\n"
            "slot-retry-count:a:0\nslot-unbootable:a:%s\nslot-successful:a:no\n"
            "slot-count:2\nsecure:yes\nproduct:%s\nmax-download-size:805306368\n"
            "partition-size:userdata: 0x1C00C0000\npartition-type:userdata:f2fs\n"
            % (aktiv, a_unbootable, product)) + ("partition-size:linux: 0x19BFFFB000\npartition-type:linux:raw\n" if linux else "")

def mkboot(path, cmdline):
    k = os.path.join(W, "kernel"); r = os.path.join(W, "ramdisk")
    open(k, "wb").write(os.urandom(70000)); open(r, "wb").write(os.urandom(30000))
    subprocess.run(["python3", "-I", MKBOOT, k, r, cmdline, path], check=True, stdout=subprocess.DEVNULL)

def targz(path, files):
    with tarfile.open(path, "w:gz") as t:
        for n, c in files:
            i = tarfile.TarInfo(n); i.size = len(c); i.mode = 0o755 if n.endswith("systemd") else 0o644
            t.addfile(i, io.BytesIO(c))

boot = os.path.join(W, "boot.img")
mkboot(boot, "mobile.root=PARTLABEL=linux mobile.qcomsoc=qcom/sdm845 mobile.vendor=oneplus mobile.model=enchilada console=ttyMSM0,115200 ro")
inst = os.path.join(W, "installer.img")
mkboot(inst, "console=ttyMSM0,115200 loglevel=4 panic=10 tuxling.installer")
rootfs = os.path.join(W, "rootfs.tar.gz")
targz(rootfs, [("etc/lisbon-rootfs", b"stand=NEU\n"), ("etc/os-release", b"PRETTY_NAME=\"Debian\"\n"),
               ("usr/lib/systemd/systemd", b"neu\n"), ("etc/hosts", b"127.0.0.1\tlocalhost\n127.0.1.1\tenchilada\n"),
               ("etc/hostname", b"enchilada\n"), ("etc/shadow", b"root:*:20000:0:99999:7:::\nmobian:$6$x:20001:0:99999:7:::\n"),
               ("neu.bin", os.urandom(9 * M))])
open(os.path.join(W, "id.pub"), "w").write("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAITEST test@pc\n")
def lk_schreib(fb):
    return [z for z in fb.splitlines() if z.split(" ")[0] in ("FLASH", "AKTIV", "ERASE", "BOOT")]
B_INST = "BOOT " + sha(inst)

def paket(path, device="enchilada", boot_=boot, inst_=inst, kaputt=False):
    parts = {"installer_image": inst_, "boot_image": boot_, "rootfs": rootfs}
    m_ = {"format": 1, "device": device, "version": "20260101.0000", "parts": {
        r: {"file": os.path.basename(f), "bytes": os.path.getsize(f), "sha256": sha(f)} for r, f in parts.items()}}
    if kaputt:
        m_["parts"]["rootfs"]["sha256"] = "0" * 64
    with zipfile.ZipFile(path, "w", zipfile.ZIP_STORED) as z:
        z.writestr("tuxling-package.json", json.dumps(m_))
        for f in parts.values():
            z.write(f, os.path.basename(f))
    return path
PAKET = paket(os.path.join(W, "tuxling-enchilada-20260101.0000.zip"))

if TEIL == "cli":
    # ---- stock table, no --android-gib: stopped before anything is written
    t = Telefon("tel1")
    slot_b = {p: sha(f) for p, f in t.devs.items() if p.endswith("_b")}
    persist = sha(t.devs["persist"])
    fw_a = {p: sha(t.devs[p + "_a"]) for p in ("abl", "modem", "xbl")}
    gpt0 = t.zeigen()
    rc, out, fb = lauf("stock-ohne-groesse", t, "lk", lk_vars(), ["install", "--installer-image", inst, "--boot", boot,
                       "--rootfs", rootfs, "--yes"])
    check("stock table without --android-gib: rc 2, nothing written", rc == 2 and lk_schreib(fb) == [] and t.zeigen() == gpt0, out)

    # ---- installation on the stock table
    pin = os.path.join(W, "pin"); open(pin, "w").write("2468\n")
    rc, out, fb = lauf("neu", t, "lk", lk_vars(), [
        "install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs, "--android-gib", "7",
        "--apps", "weiler", "--name", "op6-test", "--pin-file", pin, "--ssh-key", os.path.join(W, "id.pub"), "--yes"])
    check("new: rc 0", rc == 0, out)
    check("new: bootloader: boot (model), set-active a, boot, erase userdata, boot",
          lk_schreib(fb) == [B_INST, "AKTIV a", B_INST, "ERASE userdata", B_INST], lk_schreib(fb))
    check("new: every call with -s, no flash in the bootloader", "OHNE-S" not in fb and "FLASH" not in fb)
    g = t.zeigen()
    check("new: table userdata 7 GiB + linux", g.get("layout") == "linux" and 7 << 30 <= int(g.get("userdata_bytes", 0)) < (7 << 30) + M, g)
    check("new: boot_a = boot image", sha(t.devs["boot_a"], os.path.getsize(boot)) == sha(boot))
    check("new: dtbo_a emptied", open(t.devs["dtbo_a"], "rb").read() == bytes(M))
    check("new: slot b unchanged", {p: sha(f) for p, f in t.devs.items() if p.endswith("_b")} == slot_b)
    check("new: firmware of slot a unchanged", {p: sha(t.devs[p + "_a"]) for p in fw_a} == fw_a)
    check("new: abl reported as different, not written", "abl" in out and "reported only" in out, out)
    check("new: file system created (test)", "dateisystem: test" in out, out)
    m = t.mp
    check("new: root file system installed", open(os.path.join(m, "etc/lisbon-rootfs")).read() == "stand=NEU\n"
          and os.path.getsize(os.path.join(m, "neu.bin")) == 9 * M and not os.path.exists(os.path.join(m, "tuxling-neu")))
    check("new: update order and settings", "apps=weiler\n" in open(os.path.join(m, "var/lib/tuxling/installer/update.conf")).read()
          and "host=172.16." in open(os.path.join(m, "var/lib/tuxling/installer/update.conf")).read()
          and open(os.path.join(m, "etc/hostname")).read() == "op6-test\n"
          and "AAAAITEST" in open(os.path.join(m, "root/.ssh/authorized_keys")).read())
    z = [x.split(":") for x in open(os.path.join(m, "etc/shadow")).read().splitlines() if x.startswith("mobian:")][0]
    check("new: PIN set, date of the last change stays (0 would stop the automatic login)", z[1].startswith("$6$") and z[1] != "$6$x"
          and z[2] == "20001", z)
    bk = os.path.join(W, "neu.arbeit/backups", SER)
    bf = [f for f in os.listdir(bk) if os.path.isfile(os.path.join(bk, f))] if os.path.isdir(bk) else []
    check("new: data of the phone backed up before the table, no root file system", bf == ["persist-%s.img" % persist]
          and sha(os.path.join(bk, bf[0])) == persist and 0 < out.find("Backup persist") < out.find("partition table: userdata"), (bf, out))
    def neustarts():
        # lisbon-fastboot answers OKAY first and restarts afterwards
        for _ in range(40):
            z = open(os.path.join(t.w, "neustart.log")).read().split("\n") if os.path.exists(os.path.join(t.w, "neustart.log")) else []
            if z[-2:-1] == ["neustart system"]:
                return z
            time.sleep(0.1)
        return z
    check("new: restarts (model check, table, end)", [x for x in neustarts() if x] == ["neustart bootloader", "neustart bootloader", "neustart system"])
    check("new: everything write-protected", t.all_ro())
    check("new: erased userdata got the file system Android needs", t.userdata() == "ext4", out)

    # ---- reinstallation, user data kept, backup of the old root file system
    os.makedirs(os.path.join(m, "home/mobian"), exist_ok=True)
    open(os.path.join(m, "home/mobian/datei"), "w").write("nutzer\n")
    open(os.path.join(m, "alt.txt"), "w").write("alt\n")
    gpt1 = t.zeigen()
    rc, out, fb = lauf("wieder", t, "lk", lk_vars(aktiv="a", linux=True), [
        "install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs, "--backup", os.path.join(W, "sich"), "--yes"])
    check("again: rc 0", rc == 0, out)
    check("again: bootloader: boot only (slot a active already)", lk_schreib(fb) == [B_INST], lk_schreib(fb))
    check("again: table unchanged, no new file system", t.zeigen() == gpt1 and "dateisystem" not in out, out)
    sich = os.path.join(W, "sich", SER)
    s = [os.path.join(sich, f) for f in os.listdir(sich) if f.startswith("rootfs-") and f.endswith(".tar.gz")] if os.path.isdir(sich) else []
    namen = tarfile.open(s[0]).getnames() if s else []
    check("again: backup of the old root file system (tar.gz with /home)", "./home/mobian/datei" in namen and "./alt.txt" in namen, s)
    laeufe = [os.path.join(sich, d) for d in os.listdir(sich) if os.path.isdir(os.path.join(sich, d))] if os.path.isdir(sich) else []
    check("again: rootfs-<sha256>.tar.gz in the backup folder, run with SHA256SUMS and reference only",
          len(s) == 1 and os.path.basename(s[0]) == "rootfs-%s.tar.gz" % hashlib.sha256(open(s[0], "rb").read()).hexdigest()
          and len(laeufe) == 1 and os.listdir(laeufe[0]) == ["SHA256SUMS"]
          and "../" + os.path.basename(s[0]) in open(os.path.join(laeufe[0], "SHA256SUMS")).read()
          and subprocess.run(["sha256sum", "-c", "--quiet", "SHA256SUMS"], cwd=laeufe[0]).returncode == 0, (s, laeufe))
    check("again: /home stays, old system gone", open(os.path.join(m, "home/mobian/datei")).read() == "nutzer\n"
          and not os.path.exists(os.path.join(m, "alt.txt")))
    check("again: dtbo_a empty already", "empty already" in out, out)

    # ---- installation from a tuxling package (one zip with the three parts and their checksums)
    os.remove(os.path.join(m, "neu.bin"))
    # keyhold is set up on the phone: its PIN stays as long as the data does
    os.makedirs(os.path.join(m, "var/lib/keyhold/accounts"))
    open(os.path.join(m, "var/lib/keyhold/accounts/1000"), "w").close()
    pinzeile = lambda: [x for x in open(os.path.join(m, "etc/shadow")).read().splitlines() if x.startswith("mobian:")][0]
    args = ["install", "--tuxling", PAKET, "--no-backup", "--pin-file", pin, "--yes"]
    rc, out, fb = lauf("keyhold", t, "lk", lk_vars(aktiv="a", linux=True), args)
    check("keyhold: the PIN stays, the given one is not used", rc == 0 and "Your PIN stays as it is." in out and pinzeile().split(":")[1] == "$6$x"
          and os.path.exists(os.path.join(m, "var/lib/keyhold/accounts/1000")), out)
    rc, out, fb = lauf("keyhold-neu", t, "lk", lk_vars(aktiv="a", linux=True), args + ["--clean"])
    check("keyhold: --clean: the PIN is set", rc == 0 and "Your PIN stays" not in out and pinzeile().split(":")[1] != "$6$x", out)
    shutil.rmtree(os.path.join(m, "var/lib/keyhold"))
    os.remove(os.path.join(m, "neu.bin"))
    rc, out, fb = lauf("paket", t, "lk", lk_vars(aktiv="a", linux=True), [
        "install", "--tuxling", PAKET, "--no-backup", "--yes"])
    check("package: rc 0, installer image of the package, boot_a and root file system written",
          rc == 0 and lk_schreib(fb) == [B_INST] and sha(t.devs["boot_a"], os.path.getsize(boot)) == sha(boot)
          and os.path.getsize(os.path.join(m, "neu.bin")) == 9 * M
          and open(os.path.join(m, "home/mobian/datei")).read() == "nutzer\n", out)
    for name, p_, args, code in (
            ("paket-lisbon", paket(os.path.join(W, "p-lisbon.zip"), device="lisbon"), [], 2),
            ("paket-vertauscht", paket(os.path.join(W, "p-tausch.zip"), boot_=inst, inst_=boot), [], 2),
            ("paket-kaputt", paket(os.path.join(W, "p-kaputt.zip"), kaputt=True), [], 4),
            ("paket-und-datei", PAKET, ["--boot", boot], 2)):
        rc, out, fb = lauf(name, t, "lk", lk_vars(aktiv="a", linux=True), ["install", "--tuxling", p_, "--no-backup", "--yes"] + args)
        check("refused %-18s rc %d, nothing started" % (name, code), rc == code and lk_schreib(fb) == [], out)
    rc, out, fb = lauf("paket-check", t, "lk", lk_vars(), ["check", "--tuxling", PAKET])
    check("check names the package, no stock package asked for", rc == 0 and "tuxling 20260101.0000" in out and "stock" not in out, out)

    # ---- changing the size of userdata moves linux: only with --sauber
    rc, out, fb = lauf("groesse", t, "lk", lk_vars(aktiv="a", linux=True), [
        "install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs, "--android-gib", "9", "--no-backup", "--yes"])
    check("new userdata size without --clean: rc 2, table unchanged", rc == 2 and t.zeigen() == gpt1, out)

    # ---- repair from the running installer image
    open(t.devs["dtbo_a"], "r+b").write(b"\xd7\xb7\xab\x1e" + bytes(M - 4))
    open(t.devs["boot_a"], "r+b").write(bytes(M))
    rc, out, fb = lauf("reparieren", t, "image", lk_vars(aktiv="a", linux=True), [
        "repair", "--boot", boot, "--slot", "a", "--yes"])
    check("repair: rc 0, dtbo_a empty, boot_a = boot image, root file system stays", rc == 0 and open(t.devs["dtbo_a"], "rb").read() == bytes(M)
          and sha(t.devs["boot_a"], os.path.getsize(boot)) == sha(boot)
          and open(os.path.join(m, "home/mobian/datei")).read() == "nutzer\n", out)

    # ---- userdata erased by an earlier installer: repair creates its file system, existing data stay
    def loesche():
        with open(t.devs["userdata"], "wb") as f:
            f.truncate(64 * M)
    ud = sha(t.devs["userdata"])
    rc, out, fb = lauf("reparieren-daten", t, "image", lk_vars(aktiv="a", linux=True), ["repair", "--boot", boot, "--slot", "a", "--yes"])
    check("repair: data of Android stay", rc == 0 and sha(t.devs["userdata"]) == ud and "android-daten" not in out, out)
    loesche()
    rc, out, fb = lauf("reparieren-leer", t, "image", lk_vars(aktiv="a", linux=True), ["repair", "--boot", boot, "--slot", "a", "--yes"])
    check("repair: erased userdata gets its file system", rc == 0 and t.userdata() == "ext4", out)

    # ---- back to Android with new, empty storage
    rc, out, fb = lauf("zu-android-ohne", t, "lk", lk_vars(aktiv="a", linux=True), ["back-to-android", "--slot", "b", "--erase-userdata"])
    check("back-to-android --erase-userdata without installer image: rc 2, nothing erased", rc == 2 and lk_schreib(fb) == [], out)
    loesche()
    rc, out, fb = lauf("zu-android", t, "lk", lk_vars(aktiv="a", linux=True), [
        "back-to-android", "--slot", "b", "--erase-userdata", "--installer-image", inst])
    check("back-to-android --erase-userdata: checked, erased, file system, slot b active", rc == 0
          and lk_schreib(fb) == [B_INST, "ERASE userdata", B_INST, "AKTIV b"] and t.userdata() == "ext4", (lk_schreib(fb), out))

    # ---- refusals
    for name, zustand, v, args, code in (
            ("akku", "lk", lk_vars(linux=True).replace("4314", "3512"), [], 4),
            ("produkt", "lk", lk_vars(product="sdm660"), [], 4),
            ("fw-ohne-grund", "lk", lk_vars(linux=True), ["--copy-firmware"], 2),
            ("boot-als-installer", "lk", lk_vars(linux=True), ["--boot-statt"], 2)):
        extra = [a for a in args if a != "--boot-statt"]
        b = inst if "--boot-statt" in args else boot
        rc, out, fb = lauf(name, t, zustand, v, ["install", "--installer-image", inst, "--boot", b, "--rootfs", rootfs,
                                                  "--no-backup", "--yes"] + extra)
        check("refused %-18s rc %d, nothing written" % (name, code), rc == code and lk_schreib(fb) == [], out)
    # ---- slot a marked as not bootable: with Linux on it ("Start Android", failed starts) made active again, without it
    #      its firmware may be missing
    rep = ["repair", "--installer-image", inst, "--boot", boot, "--yes"]
    for name, v, args in (("marke", lk_vars(aktiv="b", a_unbootable="yes", linux=True), []),
                          ("marke-slot", lk_vars(aktiv="b", a_unbootable="yes", linux=True), ["--slot", "a"]),
                          ("marke-aktiv", lk_vars(aktiv="a", a_unbootable="yes", linux=True), [])):
        rc, out, fb = lauf(name, t, "lk", v, rep + args)
        check("%-11s slot with Linux marked as not bootable: made active, rc 0" % name, rc == 0
              and lk_schreib(fb)[-2:] == ["AKTIV a", B_INST] and set(lk_schreib(fb)) == {B_INST, "AKTIV a"}, (lk_schreib(fb), out))
    linux_a = open(t.devs["boot_a"], "rb").read()
    open(t.devs["boot_a"], "r+b").write(bytes(len(linux_a)))
    for name, args in (("marke-leer", []), ("marke-leer-slot", ["--slot", "a"])):
        rc, out, fb = lauf(name, t, "lk", lk_vars(aktiv="b", a_unbootable="yes", linux=True), rep + args)
        check("refused %-18s rc 4, not bootable without Linux, nothing written" % name, rc == 4 and "--copy-firmware" in out
              and lk_schreib(fb) == [B_INST], out)
    open(t.devs["boot_a"], "r+b").write(linux_a)
    open(os.path.join(W, "kein-start.break.boot"), "w").close()
    rc, out, fb = lauf("kein-start", t, "lk", lk_vars(linux=True), ["install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs,
                                                                   "--no-backup", "--yes"])
    check("abl does not start the image: said clearly, bootloader restarted, nothing written", rc != 0 and "did not start it" in out
          and lk_schreib(fb) == [B_INST] and "reboot-bootloader" in fb, out)
    v2 = os.path.join(W, "v2.img")
    d = bytearray(open(boot, "rb").read()); struct.pack_into("<I", d, 40, 2); open(v2, "wb").write(d)
    rc, out, fb = lauf("v2", t, "lk", lk_vars(linux=True), ["repair", "--installer-image", inst, "--boot", v2, "--yes"])
    check("refused boot image v2: rc 2", rc == 2 and lk_schreib(fb) == [], out)

    # ---- another model (OnePlus 6T: abl reports product sdm845 as well): stopped before any write, set-active included
    t.modell("fajita", "18801")
    vorher = {p: sha(f) for p, f in t.devs.items()}
    gpt2 = t.zeigen()
    for name, v in (("6t-aktiv-b", lk_vars(aktiv="b", linux=True)), ("6t-aktiv-a", lk_vars(aktiv="a", linux=True))):
        rc, out, fb = lauf(name, t, "lk", v, ["install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs,
                                             "--no-backup", "--yes"])
        check("refused %-18s rc 4, boot only, nothing written" % name, rc == 4 and lk_schreib(fb) == [B_INST]
              and "fajita" in out and {p: sha(f) for p, f in t.devs.items()} == vorher and t.zeigen() == gpt2, out)
    t.modell("enchilada", "17819")

    # ---- --firmware-kopieren when abl reports slot a unbootable: only the differing partitions, b -> a
    rc, out, fb = lauf("fw", t, "lk", lk_vars(aktiv="a", a_unbootable="yes", linux=True), [
        "repair", "--installer-image", inst, "--boot", boot, "--copy-firmware", "--yes"])
    check("copy-firmware: rc 0, set-active a, abl_a = abl_b, modem unchanged",
          rc == 0 and lk_schreib(fb) == [B_INST, "AKTIV a", B_INST] and sha(t.devs["abl_a"]) == sha(t.devs["abl_b"])
          and sha(t.devs["modem_a"]) == fw_a["modem"] and {p: sha(f) for p, f in t.devs.items() if p.endswith("_b")} == slot_b, out)

    # ---- pruefen in the bootloader
    # ---- backup twice in the running installer image: one file per content
    s3 = os.path.join(W, "sich3", SER)
    for n in ("sichern-1", "sichern-2"):
        rc, out, fb = lauf(n, t, "image", lk_vars(aktiv="a", linux=True), ["--model", "enchilada", "backup", "--backup", os.path.dirname(s3)])
        check(n + ": rc 0", rc == 0, out)
    dateien = [f for f in os.listdir(s3) if os.path.isfile(os.path.join(s3, f))] if os.path.isdir(s3) else []
    laeufe = [os.path.join(s3, d) for d in os.listdir(s3) if os.path.isdir(os.path.join(s3, d))] if os.path.isdir(s3) else []
    check("backup twice: one persist and one rootfs file, two runs with a reference, checksums match",
          sorted(f.split("-")[0] for f in dateien) == ["persist", "rootfs"] and len(laeufe) == 2 and "same content already" in out
          and all(os.listdir(d) == ["SHA256SUMS"] and subprocess.run(["sha256sum", "-c", "--quiet", "SHA256SUMS"], cwd=d).returncode == 0
                  for d in laeufe), (dateien, laeufe, out))
    rc, out, fb = lauf("pruefen", t, "lk", lk_vars(), ["check"])
    check("check: slots with the state of abl", rc == 0 and "a bootable, not successful, tries 0" in out
          and "b bootable, successful, tries 7" in out, out)
    t.stop()

if TEIL == "slots":
    # ---- content of the slots: what counts is the image that starts, not remainders of an Android
    N, A = "2111252325", "2109171635"
    vorschlag = {}
    def slots(name, t):
        rc, out, fb = lauf(name, t, "image", lk_vars(aktiv="a"), ["content", "--json"])
        v = re.search(r'"proposal"\s*:\s*"([ab])"', out)
        vorschlag[name] = v and v.group(1)
        try:
            return json.loads([z for z in out.splitlines() if z.startswith("{")][-1] if not out.startswith("{\n") else out)["slots"], out
        except (ValueError, KeyError, IndexError):
            return {"a": {}, "b": {}}, out
    t = Telefon("tel-slots")
    t.android("a", N); t.android("b", A)
    s_, out = slots("slots-zwei", t)
    check("slots: Android on both slots, each with its build", all(s_[x].get("content") == "android" and s_[x].get("complete") for x in "ab")
          and s_["a"]["system"] == N and s_["b"]["system"] == A, out)
    whole = s_
    check("slots: newer Android on a: tuxling goes to b", vorschlag["slots-zwei"] == "b", out)
    t.android("a", A); t.android("b", N)
    s_, out = slots("slots-b-neuer", t)
    check("slots: newer Android on b: tuxling goes to a", vorschlag["slots-b-neuer"] == "a", out)
    t.android("a", N)
    s_, out = slots("slots-gleich", t)
    check("slots: same build on both: the slot that is not active", vorschlag["slots-gleich"] == "b", out)
    t.android("b", A)
    br = os.path.join(W, "slots-break.break"); open(br, "w").write("x\n" * 3)
    s_, out = slots("slots-break", t)
    check("slots: broken USB transfers are repeated, same result", os.path.getsize(br) == 0 and s_ == whole, out)
    open(os.path.join(W, "slots-dead.break"), "w").write("x\n" * 500)
    rc, out, fb = lauf("slots-dead", t, "image", lk_vars(aktiv="a"), ["content", "--json"])
    check("slots: no transfer works: an error, no statement about the slots", rc != 0 and "USB transfer" in out and '"slots"' not in out, out)
    with open(t.devs["boot_a"], "r+b") as f:
        f.write(open(boot, "rb").read())
    s_, out = slots("slots-rest", t)
    check("slots: tuxling over a stock image (footer, system and vendor left behind) is Linux", s_["a"].get("content") == "linux"
          and not s_["a"]["complete"] and "remainder" in s_["a"]["text"] and s_["b"].get("complete") is True, out)
    check("slots: the slot with tuxling is taken again", vorschlag["slots-rest"] == "a", out)
    t.android("b", A, vendor=N)
    s_, out = slots("slots-gemischt", t)
    check("slots: system and vendor of different builds: not complete", s_["b"].get("content") == "android" and s_["b"]["complete"] is False, out)
    t.android("b", A, boot=N)
    s_, out = slots("slots-boot-fremd", t)
    check("slots: boot image of another build: not complete", s_["b"].get("complete") is False, out)
    t.android("b", N, footer=False)
    s_, out = slots("slots-ohne-fuss", t)
    check("slots: without a footer the header decides (patch level)", s_["b"].get("complete") is True, out)
    with open(t.devs["boot_b"], "r+b") as f:
        f.seek(20000); f.write(b"kaputt")
    s_, out = slots("slots-kaputt", t)
    check("slots: damaged boot image: not complete", s_["b"].get("complete") is False and "damaged" in s_["b"]["text"], out)
    with open(t.devs["boot_b"], "r+b") as f:
        f.write(bytes(M))
    s_, out = slots("slots-leer", t)
    check("slots: empty boot partition", s_["b"].get("content") == "empty", out)
    t.stop()
    t = Telefon("tel-verlust")
    ue = os.path.join(t.w, "sys/class/block/sda1/uevent"); alt = open(ue).read()
    open(ue, "w").write(alt.replace("persist", "fehlt"))
    gpt0 = t.zeigen()
    rc, out, fb = lauf("ohne-persist", t, "image", lk_vars(aktiv="a"), ["install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs,
                                                                     "--android-gib", "7", "--no-upgrade", "--slot", "a", "--yes"])
    check("backup of the phone data fails: stopped, table unchanged", rc != 0 and "partition persist not found" in out and t.zeigen() == gpt0, out)
    open(ue, "w").write(alt)
    t.android("a", N)
    vorher = {p: sha(f) for p, f in t.devs.items()}; gpt0 = t.zeigen()
    W_ARGS = ["install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs, "--android-gib", "7", "--no-upgrade", "--yes"]
    rc, out, fb = lauf("verlust", t, "lk", lk_vars(aktiv="a"), W_ARGS + ["--slot", "a"])
    check("only Android on slot a: rc 4, nothing written", rc == 4 and "--replace-android" in out and lk_schreib(fb) == [B_INST]
          and t.zeigen() == gpt0 and {p: sha(f) for p, f in t.devs.items()} == vorher, out)
    rc, out, fb = lauf("verlust-ok", t, "image", lk_vars(aktiv="a"), W_ARGS + ["--slot", "a", "--replace-android"])
    check("only Android on slot a: --replace-android goes on", rc == 0 and sha(t.devs["boot_a"], os.path.getsize(boot)) == sha(boot), out)
    t.stop()

    # ---- the newest Android is on slot a (active): tuxling goes to slot b, slot a stays as it is
    t = Telefon("tel-b")
    t.android("a", N); t.android("b", A)
    alt = {p: sha(f) for p, f in t.devs.items()}
    gleich = [p for p in alt if p[-2:] == "_a" or p in ("abl_b", "modem_b", "xbl_b", "system_b", "vendor_b", "vbmeta_b", "persist")]
    rc, out, fb = lauf("nach-b", t, "lk", lk_vars(aktiv="a"), W_ARGS)
    check("target b: read on a, set-active b, erase userdata, everything on b", rc == 0
          and lk_schreib(fb) == [B_INST, "AKTIV b", B_INST, "ERASE userdata", B_INST], out + str(lk_schreib(fb)))
    check("--no-upgrade without apps: the phone is still waited for (camera tuning)",
          "waiting for the USB network of the phone" in out, out)
    check("target b: boot_b written, dtbo_b empty, root file system there", sha(t.devs["boot_b"], os.path.getsize(boot)) == sha(boot)
          and open(t.devs["dtbo_b"], "rb").read() == bytes(M) and os.path.exists(os.path.join(t.mp, "neu.bin")))
    check("target b: slot a, firmware and system of b unchanged", [p for p in gleich if sha(t.devs[p]) != alt[p]] == [])
    rc, out, fb = lauf("nach-b-wieder", t, "lk", lk_vars(aktiv="b", linux=True), W_ARGS[:7] + ["--no-upgrade", "--no-backup", "--yes"])
    check("target b: again on b, slot a unchanged", rc == 0 and lk_schreib(fb) == [B_INST]
          and [p for p in gleich if sha(t.devs[p]) != alt[p]] == [], out + str(lk_schreib(fb)))
    rc, out, fb = lauf("b-aus-image-a", t, "image", lk_vars(aktiv="b", linux=True), ["repair", "--installer-image", inst, "--boot", boot, "--slot", "b", "--yes"])
    check("target b: repair from the running installer image", rc == 0 and [p for p in gleich if sha(t.devs[p]) != alt[p]] == [], out)
    t.stop()

if TEIL == "gui":
    # ---- graphical assistant (needs Xvfb): installation on the stock table and again with kept data
    usb = os.path.join(W, "usb"); os.makedirs(os.path.join(usb, "1-6"))
    def edl(vendor, product):
        return ["write:%s/1-6/idVendor=%s" % (usb, vendor), "write:%s/1-6/idProduct=%s" % (usb, product)]
    def gui(name, tel, vars_, steps, releases="http://127.0.0.1:1/"):
        log = os.path.join(W, name + ".fb"); open(log, "w").close()
        zf = os.path.join(W, name + ".zustand"); open(zf, "w").write("lk\n")
        vf = os.path.join(W, name + ".vars"); open(vf, "w").write(vars_)
        env = dict(os.environ, FAKE_FB_LOG=log, FAKE_FB_ZUSTAND=zf, FAKE_FB_VARS=vf, FAKE_FB_SERIAL=SER,
                   FAKE_FB_PORT=str(tel.port), FAKE_FB_BOOT_HOOK=tel.hook)
        home = os.path.join(W, "gui-home")
        p_ = subprocess.Popen(["xvfb-run", "-a", "-s", "-screen 0 1280x1000x24", "java", "-Dtuxling.second=50", "-Duser.home=" + home,
                               "-Dtuxling.releases=" + releases, "-Dtuxling.usb=" + usb, "-cp", JAR + ":" + os.path.join(W, "klicker"),
                               "tuxling.installer.pruef.Klicker", FAKE] + steps, env=env, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True)
        out = p_.communicate(timeout=400)[0]
        open(os.path.join(W, name + ".log"), "w").write(out)
        return p_.returncode, out, open(log).read()

    if shutil.which("xvfb-run"):
        def shot(n):
            return "shot:" + os.path.join(W, "gui-%s.png" % n)
        home = os.path.join(W, "gui-home", "tuxling-installer", "images")
        os.makedirs(home)
        shutil.copy(PAKET, home)
        t = Telefon("tel-gui")
        t.android("a", "2111252325"); t.android("b", "2109171635")
        slot_a = {p: sha(f) for p, f in t.devs.items() if p.endswith("_a")}
        # the release server answers, but has no release for this phone
        class Leer(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200); self.send_header("Content-Length", "2"); self.end_headers(); self.wfile.write(b"[]")
            def log_message(self, *a): pass
        srv = http.server.HTTPServer(("127.0.0.1", 0), Leer)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        rc, out, fb = gui("gui-ohne-release", t, lk_vars(aktiv="a"), [
            "click:I understand", "click:OnePlus 6", "click:Next", "see:tuxling 20260101.0000", "click:Next", "see:It reads both slots"],
            "http://127.0.0.1:%d/" % srv.server_address[1])
        check("gui: release list empty: the package on this computer is chosen", rc == 0, out)
        srv.shutdown()
        shutil.rmtree(os.path.join(W, "gui-home/.config"))
        rc, out, fb = gui("gui-ohne-telefon", t, lk_vars(aktiv="a"), [
            "click:I understand", "click:OnePlus 6", "click:Next", "see:tuxling 20260101.0000", "state:off", "click:Next",
            "see:No phone in fastboot mode found", "see:Volume up + Power", "calm:No phone in fastboot mode found", "click:Back", "see:tuxling 20260101.0000",
            "click:Next", "see:No phone in fastboot mode found", "calm:No phone in fastboot mode found",
            shot("ohne-telefon")] + edl("05c6", "9008") + ["see:emergency mode of Qualcomm", "calm:emergency mode of Qualcomm", shot("edl")]
            + edl("2a70", "4ee7") + ["see:No phone in fastboot mode found"] + edl("05c6", "9008") + ["see:emergency mode of Qualcomm", "state:lk", "see:It reads both slots", "calm:It reads both slots"])
        check("gui: no phone: calm page, emergency mode recognised, found once in fastboot", rc == 0 and lk_schreib(fb) == [], out)
        shutil.rmtree(os.path.join(W, "gui-home/.config"))
        rc, out, fb = gui("gui-gesperrt", t, lk_vars(aktiv="a").replace("unlocked:yes", "unlocked:no"), [
            "click:I understand", "see:Which phone", shot("modell"), "click:OnePlus 6", "click:Next", "see:tuxling 20260101.0000",
            shot("modus"), "click:Next", "see:bootloader locked", shot("gesperrt"), "click:Unlock", "see:OEM unlocking", "click:Cancel"])
        check("gui: locked bootloader: unlock offered, nothing written", rc == 0 and lk_schreib(fb) == [], out)
        rc, out, fb = gui("gui-neu", t, lk_vars(aktiv="a"), [
            "see:Which phone", "click:Next", "see:tuxling 20260101.0000", "click:Next", "see:It reads both slots", shot("verbinden"),
            "click:Start the installer image", "see:not installed", "see:Slot b (recommended)", "see:Android on slot a is complete", "absent:Stock data", shot("inhalt"),
            "click:Slot a", "see:will load an update", shot("inhalt-neueres"), "click:Slot b", "absent:will load an update", "click:Next",
            "see:Split of the storage", "spin:9", shot("partitionen"), "click:Next", "see:Weiler", "click:Update the system",
            "click:Next", "see:Phone name", "see:Repeat the PIN", "absent:Your PIN stays", shot("einstellungen"), "click:Next", "see:userdata (Android) 9 GiB", shot("zusammenfassung"),
            "click:Understood", "click:Install", "see:Written. The phone starts", shot("lauf")])
        g = t.zeigen()
        check("gui: installation on the stock table with 9 GiB for Android", rc == 0 and g.get("layout") == "linux"
              and 9 << 30 <= int(g.get("userdata_bytes", 0)) < (9 << 30) + M
              and lk_schreib(fb) == [B_INST, "AKTIV b", B_INST, "ERASE userdata", B_INST], out + str(lk_schreib(fb)))
        check("gui: boot_b, dtbo_b and root file system written, slot a unchanged",
              sha(t.devs["boot_b"], os.path.getsize(boot)) == sha(boot) and open(t.devs["dtbo_b"], "rb").read() == bytes(M)
              and os.path.exists(os.path.join(t.mp, "neu.bin")) and {p: sha(f) for p, f in t.devs.items() if p.endswith("_a")} == slot_a)
        os.makedirs(os.path.join(t.mp, "home/mobian"), exist_ok=True)
        open(os.path.join(t.mp, "home/mobian/datei"), "w").write("nutzer\n")
        os.makedirs(os.path.join(t.mp, "var/lib/keyhold/accounts"))
        open(os.path.join(t.mp, "var/lib/keyhold/accounts/1000"), "w").close()
        gpt1 = t.zeigen()
        rc, out, fb = gui("gui-wieder", t, lk_vars(aktiv="a", linux=True), [
            "click:Next", "click:Next", "see:It reads both slots", "click:Start the installer image", "see:Keep my data", "see:Slot b (recommended)",
            shot("inhalt-alt"), "click:Next", "see:The split stays", "click:Next", "see:Weiler", "click:Next", "see:Phone name",
            "see:Your PIN stays as it is.", "absent:Repeat the PIN", shot("pin-bleibt"), "click:Next",
            "see:user data stays", "click:Understood", "click:Install", "see:Written. The phone starts"])
        check("gui: again: data kept, table unchanged, backup made", rc == 0 and t.zeigen() == gpt1
              and lk_schreib(fb) == [B_INST, "AKTIV b", B_INST] and {p: sha(f) for p, f in t.devs.items() if p.endswith("_a")} == slot_a
              and open(os.path.join(t.mp, "home/mobian/datei")).read() == "nutzer\n"
              and any(f.startswith("rootfs-") for f in os.listdir(os.path.join(W, "gui-home/tuxling-installer/backup", SER))), out)
        # the Moto G60s in the same assistant: its own package, pages and connection check
        li, lb = os.path.join(W, "l-installer.img"), os.path.join(W, "l-boot.img")
        for f, c in ((li, "bootopt=64S3 lisbon.installer"), (lb, "bootopt=64S3")):
            subprocess.run(["python3", "-I", MKBOOT.replace("_v0", "_v2"), os.path.join(W, "kernel"), os.path.join(W, "ramdisk"),
                            os.path.join(W, "ramdisk"), c, f], check=True, stdout=subprocess.DEVNULL)
        paket(os.path.join(home, "tuxling-lisbon-20260101.0000.zip"), device="lisbon", boot_=lb, inst_=li)
        lv = ("product: lisbon\nsku: XT2133-2\nsecurestate: flashing_unlocked\nslot-count: 2\ncurrent-slot: _b\n"
              "slot-bootable:_a: yes\nslot-bootable:_b: yes\nslot-successful:_b: yes\n")
        rc, out, fb = gui("gui-lisbon", t, lv, [
            "click:Motorola", "click:Next", "see:tuxling-lisbon-", "see:tuxling 20260101.0000", "click:Next", "see:Phones found",
            "see:Target slot for tuxling", "see:Stock data", "absent:It reads both slots", shot("lisbon")])
        rc2, out2, fb2 = gui("gui-lisbon-ohne", t, lv, ["click:Next", "see:tuxling-lisbon-", "state:off", "click:Next",
            "see:No phone in fastboot mode found", "see:Volume down + Power", "calm:No phone in fastboot mode found", shot("lisbon-ohne"), "state:lk", "see:Target slot for tuxling"])
        check("gui: Moto G60s: no phone: calm, says how to get there", rc2 == 0 and lk_schreib(fb2) == [], out2)
        check("gui: Moto G60s: own package, connection page with target slot and stock data", rc == 0 and lk_schreib(fb) == [], out)
        t.stop()
    else:
        print("  graphical assistant: skipped (xvfb-run missing)")
sys.exit(0 if ok else 1)
PYEOF
