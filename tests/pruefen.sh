#!/bin/sh
# Checks of the installer on the PC, without a phone:
#   1. format code (Pruefungen: JSON, sparse, tar, boot image, last paths, USB network of lisbon, update proxy with the
#      phone side installer-update of the tuxling repo)
#   2. runs of the jar against the fastboot service of the installer image running on the PC: lisbon-fastboot (TCP
#      transport) with lisbon-installer-oem, lisbon-schreiben, lisbon-stock-schreiben, lisbon-stock, lisbon-gpt of the
#      tuxling repo on a simulated /sys and /dev, lisbon-super as a stub; the bootloader is tests/fake-fastboot.sh,
#      which hands every command to the real fastboot program once the installer image "runs".
#      Cases: installation from the bootloader (installer image to boot_a, set-active, stock data from the package,
#      calibration archive, backup with lk once per content, firmware of the whole slot with an own lk from the
#      firmware folder, partition table, vendor_boot, rootfs, settings with the update order, boot image, lk last and
#      read back, erase of userdata and metadata in the bootloader, the phone not coming back for the update), repair in the running installer image without calibrations
#      and without backup (no read of lk before its write), own image unknown or of another version, backup twice,
#      copy of lk from the other slot, write to the other slot refused, wrong slot, content --json, locked bootloader,
#      not confirmed, --yes without --slot, invalid name, unlock-data, check.
#      Recognition of the slots in the bootloader (oem partition sha256 of the fake: Android 25-13 with its firmware on
#      slot b, unknown content on a, later tuxling), proposal and its use without --slot, shifted answers of the
#      bootloader, stock data from the phone refused before the first write, stop report, default backup of the
#      device partitions per serial number, tuxling package from build/tuxling-paket.sh of the tuxling repo (root file
#      system streamed from the zip, a running installer image replaced through the bootloader, damaged package
#      refused), back-to-android with --erase-userdata, stock package of another version named by check.
# Inputs (environment): LISBON_STOCK (unpacked package or zip), TUXLING (checkout of the tuxling repo),
# TUXLING_CALIBRATIONS (calibration archive, default ~/tuxling-installer/calibrations.tar.gz).
set -eu
cd "$(dirname "$0")/.."
P=$PWD
W=$P/build/pruefen
STOCK=${LISBON_STOCK:?LISBON_STOCK: unpacked stock package or zip}
TUXLING=${TUXLING:?TUXLING: checkout of the tuxling image repository}
KAL=${TUXLING_CALIBRATIONS:-$HOME/tuxling-installer/calibrations.tar.gz}
JAR=$P/out/tuxling-installer.jar
PATH=$PATH:/usr/sbin:/sbin
export PATH
[ -f "$JAR" ] || ./build.sh
rm -rf "$W"
mkdir -p "$W/bin"
javac -encoding UTF-8 -Xlint:all -Werror -cp build/cls -d "$W/cls" test/tuxling/installer/pruef/*.java
fehler=0

echo "1. Formats, USB network, update proxy"
java -cp "build/cls:$W/cls" tuxling.installer.pruef.Pruefungen "$TUXLING" || fehler=$((fehler + 1))

echo "2. Runs against the installer image (TCP) and a simulated bootloader"
I=$TUXLING/rootfs/devices/lisbon/installer
S=$TUXLING/rootfs/devices/lisbon/initramfs
gcc -O2 -Wall -Wextra -Werror -pthread -o "$W/bin/lisbon-fastboot" "$S/src/lisbon-fastboot.c"
gcc -O2 -Wall -Wextra -Werror -o "$W/bin/lisbon-stock" "$S/src/lisbon-stock.c"
gcc -O2 -Wall -Wextra -Werror -o "$W/bin/lisbon-gpt" "$S/src/lisbon-gpt.c"
cp "$I/lisbon-installer-oem" "$I/lisbon-schreiben" "$I/lisbon-stock-schreiben" "$S/lisbon-slot" "$W/bin/"
cat > "$W/bin/blockdev" <<'STUBEOF'
#!/bin/sh
d=${2##*/}
case "$1" in
	--setro) echo 1 > "$LISBON_SYS/class/block/$d/ro" ;;
	--setrw) echo 0 > "$LISBON_SYS/class/block/$d/ro" ;;
	--flushbufs) ;;
	*) exit 1 ;;
esac
STUBEOF
cat > "$W/bin/cryptpw" <<'STUBEOF'
#!/bin/sh
exec openssl passwd -6 "$3"
STUBEOF
cat > "$W/bin/lisbon-super" <<'STUBEOF'
#!/bin/sh
case "$1" in
	anlegen) echo "lisbon-super: area present" ;;
	einspielen) cat > "$STUB_ZIEL"; echo "lisbon-super: eingespielt: stand=TEST" ;;
	einhaengen|aushaengen) ;;
esac
STUBEOF
chmod 755 "$W"/bin/*
cp "$KAL" "$W/calibrations.tar.gz" || { echo "  ERROR: calibration archive $KAL"; fehler=$((fehler + 1)); }
python3 -I - "$W" "$JAR" "$STOCK" "$P/tests/fake-fastboot.sh" "$TUXLING" <<'PYEOF' || fehler=$((fehler + 1))
import hashlib, json, os, shutil, socket, struct, subprocess, sys, tarfile, time
W, JAR, STOCK, FAKE, TUXLING = sys.argv[1:6]
ok = True
M = 1 << 20
SIZES = {"md1img": 128 * M, "scp": 6 * M, "sspm": M, "spmfw": M, "tee": 5 * M, "dtbo": 8 * M, "gz": 4 * M,
         "audio_dsp": 4 * M, "cam_vpu1": 4 * M, "cam_vpu2": 16 * M, "cam_vpu3": M, "logo": 16 * M, "vbmeta": M,
         "vbmeta_system": M, "lk": 2 * M, "vendor_boot": 64 * M, "boot": 32 * M}
FW = ["md1img", "scp", "sspm", "spmfw", "tee", "dtbo", "gz", "audio_dsp", "cam_vpu1", "cam_vpu2", "cam_vpu3", "logo",
      "vbmeta", "vbmeta_system", "lk"]
FASSUNG = "S3RLS32.114-25-13"

def check(name, cond, info=""):
    global ok
    print("  %-62s %s" % (name, "ok" if cond else "ERROR " + str(info).strip().replace("\n", " | ")[-600:]))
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

def bootimg(path, cmdline, kernel):
    page = 4096
    hdr = bytearray(page)
    hdr[0:8] = b"ANDROID!"
    struct.pack_into("<10I", hdr, 8, len(kernel), 0x40080000, 0, 0x47c80000, 0, 0, 0x4bc80000, page, 2, 0)
    hdr[64:64 + len(cmdline)] = cmdline.encode()
    open(path, "wb").write(bytes(hdr) + kernel + b"\0" * (-len(kernel) % page))

class Telefon:
    """Simulated phone: /sys, /dev, mount point, fastboot service on TCP."""
    def __init__(self, name):
        self.w = os.path.join(W, name)
        shutil.rmtree(self.w, ignore_errors=True)
        self.devs = {}
        os.makedirs(os.path.join(self.w, "sys/class/block")); os.makedirs(os.path.join(self.w, "dev/mapper"))
        os.makedirs(os.path.join(self.w, "fb"))
        i = 0
        self.dev("sdc", None, 0)
        for s in "ab":
            for p, n in SIZES.items():
                i += 1
                d = self.dev("sdc%d" % i, p + "_" + s, n)
                with open(d, "r+b") as f:
                    f.write(hashlib.sha256((p + s).encode()).digest() * 128)
        self.dev("sdc%d" % (i + 1), "super", 8 * M)
        self.dev("sdc%d" % (i + 2), "nvdata", 2 * M)
        self.dev("sdc%d" % (i + 3), "utagsBackup", M)
        for p, f in self.devs.items():
            with open(f, "r+b") as x:
                if p in ("nvdata", "utagsBackup"):
                    x.write(hashlib.sha256(p.encode()).digest() * 64)
        self.parts = os.path.join(self.w, "parts")
        os.makedirs(self.parts)
        for p, f in self.devs.items():
            os.symlink(f, os.path.join(self.parts, p))
        self.dev("sda", None, 0); self.dev("sda1", "userdata", M); self.dev("sda2", "flashinfo", M)
        self.lu = os.path.join(self.w, "dev/sda")
        with open(self.lu, "wb") as f:
            f.truncate(16 << 30)
        subprocess.run(["sfdisk", "-q", self.lu], input="label: gpt\nsize=15G, name=userdata\nsize=16M, name=flashinfo\n",
                       text=True, check=True, stdout=subprocess.DEVNULL)
        self.mp = os.path.join(self.w, "mnt")
        os.makedirs(os.path.join(self.mp, "mobian/etc"))
        open(os.path.join(self.mp, "mobian/etc/lisbon-rootfs"), "w").write("stand=TEST\n")
        open(os.path.join(self.mp, "mobian/etc/shadow"), "w").write("root:*:20000:0:99999:7:::\nmobian:$6$alt:20000:0:99999:7:::\n")
        open(os.path.join(self.mp, "mobian/etc/hosts"), "w").write("127.0.0.1\tlocalhost\n127.0.1.1\tmobian\n")
        cmd = os.path.join(self.w, "cmdline")
        open(cmd, "w").write("androidboot.slot_suffix=_a androidboot.serialno=TEST0001\n")
        self.ziel = os.path.join(self.w, "rootfs.ziel")
        self.env = dict(os.environ, PATH=os.path.join(W, "bin") + ":" + os.environ["PATH"],
                        LISBON_SYS=os.path.join(self.w, "sys"), LISBON_DEV=os.path.join(self.w, "dev"),
                        LISBON_CMDLINE=cmd, LISBON_TEST="1", LISBON_MP=self.mp, LISBON_GPT_BS="512",
                        LISBON_TEST_LOG=os.path.join(self.w, "neustart.log"), STUB_ZIEL=self.ziel)
        s = socket.socket(); s.bind(("127.0.0.1", 0)); self.port = s.getsockname()[1]; s.close()
        self.proc = subprocess.Popen([os.path.join(W, "bin/lisbon-fastboot"), "-t", str(self.port), "-d",
                                      os.path.join(self.w, "fb"), "-h", os.path.join(W, "bin/lisbon-installer-oem"),
                                      "-s", "TEST0001", "-p", "lisbon"], env=self.env,
                                     stdout=open(os.path.join(self.w, "fastboot.log"), "w"), stderr=subprocess.STDOUT)
        for _ in range(100):
            if os.path.exists(os.path.join(self.w, "fb/bereit")):
                break
            time.sleep(0.05)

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

    def all_ro(self):
        b = os.path.join(self.w, "sys/class/block")
        return all(open(os.path.join(b, d, "ro")).read().strip() == "1" for d in os.listdir(b))

    def stop(self):
        self.proc.terminate(); self.proc.wait()

def lauf(name, tel, zustand, vars_, args, stdin="", extra=None):
    log = os.path.join(W, name + ".fb")
    open(log, "w").close()
    zf = os.path.join(W, name + ".zustand"); open(zf, "w").write(zustand + "\n")
    vf = os.path.join(W, name + ".vars"); open(vf, "w").write(vars_)
    env = dict(os.environ, FAKE_FB_LOG=log, FAKE_FB_ZUSTAND=zf, FAKE_FB_VARS=vf, FAKE_FB_SERIAL="TEST0001",
               FAKE_FB_PORT=str(tel.port if tel else 1))
    if tel:
        env["FAKE_FB_PARTS"] = tel.parts
    env.update(extra or {})
    r = subprocess.run(["java", "-jar", JAR, "--fastboot", FAKE, "--work", os.path.join(W, name + ".arbeit"),
                        "--wait", "20", "--update-wait", "3"] + args, env=env, input=stdin, capture_output=True, text=True, timeout=900)
    open(os.path.join(W, name + ".log"), "w").write(r.stdout + r.stderr)
    return r.returncode, r.stdout + r.stderr, open(log).read()

LK = ("product: lisbon\nsecurestate: flashing_unlocked\nsku: XT2133-2\nslot-count: 2\ncurrent-slot: b\n"
      "slot-successful:_a: yes\nslot-successful:_b: yes\nslot-bootable:_a: Yes\nslot-bootable:_b: Yes\n"
      "max-download-size: 268435456\nis-userspace: no\nro.build.fingerprint[0]: motorola/lisbon_retaile/lisbon:12/\n"
      "ro.build.fingerprint[1]: S3RLS32.114-25-13/cdb96c:user/rele\nro.build.fingerprint[2]: ase-keys\n")
boot = os.path.join(W, "boot.img"); bootimg(boot, "console=null lisbon.ufs=root", os.urandom(300000))
inst = os.path.join(W, "installer.img"); bootimg(inst, "console=null lisbon.installer", os.urandom(200000))
rootfs = os.path.join(W, "rootfs.tar.gz")
with open(rootfs, "wb") as f:
    f.write(b"\x1f\x8b")
    for _ in range(300):
        f.write(os.urandom(M))
debs = os.path.join(W, "debs"); os.makedirs(debs)
open(os.path.join(debs, "meine-app_1.0_arm64.deb"), "wb").write(b"!<arch>\n" + os.urandom(5000))
open(os.path.join(W, "pin"), "w").write("4711\n")
key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAITEST test@pc"
open(os.path.join(W, "id.pub"), "w").write(key + "\n")
# own lk in a firmware folder, known through bekannt.txt
eigen = os.path.join(W, "fw-eigen"); os.makedirs(eigen)
lk_eigen = os.path.join(eigen, "lk.img"); open(lk_eigen, "wb").write(os.urandom(1773152))
open(os.path.join(eigen, "bekannt.txt"), "w").write("# test\nlk %s %s eigenes lk\n" % (sha(lk_eigen), FASSUNG))

def fb_befehle(fb):
    """Commands of the fake fastboot log while the installer image runs: (index, words without -s SERIAL)."""
    return [z.split()[2:] for z in fb.splitlines() if z.startswith("-s ")]

def flash_folge(fb):
    return [b[1] for b in fb_befehle(fb) if b[:1] == ["flash"]]

# ---- slot b holds Android 25-13 (stock boot and firmware), slot a unknown content
t = Telefon("tel1")
for p in FW + ["boot"]:
    with open(t.devs[p + "_b"], "r+b") as f:
        f.write(open(os.path.join(STOCK, p + ".img"), "rb").read())
vorher_b = {p: sha(f) for p, f in t.devs.items() if p.endswith("_b")}
rc, out, fb = lauf("erkennung", t, "lk", LK, ["check", "--json"])
j = json.loads(out) if rc == 0 and out.strip().startswith("{") else {}
check("check: slot b Android 25-13 with its firmware, slot a unknown, proposal a with a warning",
      j.get("slots", {}).get("b", {}).get("content") == "android" and j["slots"]["b"].get("version") == FASSUNG
      and j["slots"]["b"].get("firmware_differs") == [] and j["slots"]["a"]["content"] == "unknown"
      and j["proposal"]["target"] == "a" and j["proposal"]["stock"] == "phone"
      and "Android %s is on slot b and stays; tuxling goes to slot a." % FASSUNG in j["proposal"]["text"]
      and any("unknown boot image" in w for w in j["proposal"]["warnings"]), out)
check("check: only checksum commands in the bootloader",
      all(b[:1] == ["getvar"] or b[:3] == ["oem", "partition", "sha256"] for b in fb_befehle(fb)), fb)
rc, out, fb = lauf("ohne-slot-unbekannt", t, "lk", LK, ["install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs, "--yes"])
check("install without --slot, unknown content on the proposed slot: rc 2, nothing written",
      rc == 2 and "FLASH" not in fb and "unknown boot image" in out, out)
rc, out, fb = lauf("versatz", t, "lk", LK, ["check"], extra={"FAKE_FB_VERSATZ": "1"})
check("bootloader answers out of order: rc 6, restart named, nothing written", rc == 6 and "out of order" in out
      and "reboot-bootloader" in out and "FLASH" not in fb, out)
rc, out, fb = lauf("stock-telefon-falsch", t, "lk", LK.replace("current-slot: b", "current-slot: a"),
                   ["install", "--slot", "b", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs, "--yes"])
check("--slot b over the Android, stock data from the phone: rc 4 before the first write", rc == 4 and "FLASH" not in fb
      and "stock data from the phone are not possible" in out and "Written: nothing" in out and "Untouched: slot a" in out, out)

# ---- installation from the bootloader
rc, out, fb = lauf("neu", t, "lk", LK, [
    "install", "--phone", "TEST0001", "--slot", "a", "--installer-image", inst, "--boot", boot,
    "--rootfs", rootfs, "--stock", STOCK, "--calibrations", os.path.join(W, "calibrations.tar.gz"),
    "--android-gib", "3", "--apps", "weiler,linauto-ui", "--debs", debs, "--name", "tuxling-0001",
    "--pin-file", os.path.join(W, "pin"),
    "--ssh-key", os.path.join(W, "id.pub"), "--backup", os.path.join(W, "sicherung"),
    "--backup-partitions", "tee,dtbo,vendor_boot,lk,rootfs", "--firmware", eigen, "--yes"])
check("new: rc 0", rc == 0, out)
check("new: warnings before boot_a: unknown content, no backup possible, lisbon cannot start from memory",
      "boot_a holds an unknown boot image" in out and "cannot start an image from memory" in out, out)
lk = [z for z in fb.splitlines() if z.split(" ")[0] in ("FLASH", "AKTIV", "ERASE")]
check("new: bootloader: installer image to boot_a, slot a, at the end erase metadata/userdata",
      lk == ["FLASH boot_a %s %d" % (sha(inst), os.path.getsize(inst)), "AKTIV a", "ERASE metadata", "ERASE userdata"], lk)
check("new: every call with -s", "OHNE-S" not in fb)
check("new: firmware from the package on slot a (all but lk)",
      all(sha(t.devs[p + "_a"], os.path.getsize(os.path.join(STOCK, p + ".img"))) == sha(os.path.join(STOCK, p + ".img"))
          for p in FW if p != "lk"))
check("new: lk_a = own lk from the firmware folder", sha(t.devs["lk_a"], os.path.getsize(lk_eigen)) == sha(lk_eigen)
      and "bekannt.txt: " + FASSUNG + ", eigenes lk" in out, out)
ff = flash_folge(fb)
check("new: firmware before boot_a, lk_a as the last write, read back afterwards",
      ff[-2:] == ["boot_a", "lk_a"] and set(ff[:-2]) >= {p + "_a" for p in FW if p != "lk"}
      and ["oem", "pruefsumme", "lk_a", "0", str(os.path.getsize(lk_eigen))] in fb_befehle(fb)[[b[:2] for b in fb_befehle(fb)].index(["flash", "lk_a"]):], ff)
check("new: boot_a = boot image", sha(t.devs["boot_a"], os.path.getsize(boot)) == sha(boot))
vb = open(t.devs["vendor_boot_a"], "rb").read(4096).split(b"\0")[0].decode(errors="replace")
check("new: vendor_boot_a with stock data 25-13 and calibrations",
      vb.startswith("LISBON-STOCK 1") and "stock=S3RLS32.114-25-13" in vb and "kamera-tunings" in vb and "sprachparameter" in vb, vb)
km = json.load(open("res/komponenten/keymaster-laufzeit.json"))["dateien"]
with open(t.devs["vendor_boot_a"], "rb") as f:
    f.seek(4096)
    try:
        nutz = {i.name: i.mode for i in tarfile.open(fileobj=f, mode="r|")}
    except tarfile.TarError as e:
        nutz = {}
with open(t.devs["vendor_boot_a"], "rb") as f:
    f.seek(4096)
    manifest = tarfile.open(fileobj=f, mode="r|").next()
    f.seek(4096 + 512)
    manifest = f.read(manifest.size).decode().splitlines()
check("new: 18 files for the security chip in the stock data, as described",
      len(km) == 18 and all("%s  %s" % (d["sha256"][FASSUNG], d["ziel"]) in manifest
                            and nutz.get(d["ziel"]) == int(d.get("modus", "644"), 8) for d in km), nutz)
check("new: slot b unchanged", {p: sha(f) for p, f in t.devs.items() if p.endswith("_b")} == vorher_b)
check("new: root file system arrived byte for byte (2 chunks)", os.path.exists(t.ziel) and sha(t.ziel) == sha(rootfs) and "chunk 2/2" in out)
m = os.path.join(t.mp, "mobian")
uc = os.path.join(m, "var/lib/tuxling/installer/update.conf")
u = dict(z.split("=", 1) for z in open(uc).read().splitlines()) if os.path.exists(uc) else {}
dsha = sha(os.path.join(debs, "meine-app_1.0_arm64.deb"))
check("new: update order (USB address of the PC from the serial, apps, own .deb with checksum)",
      u.get("port") == "48011" and u.get("host", "").startswith("172.16.") and len(u.get("token", "")) == 32
      and u.get("upgrade") == "yes" and u.get("apps") == "weiler linauto-ui" and u.get("debs") == "meine-app_1.0_arm64.deb:" + dsha, u)
check("new: settings", open(os.path.join(m, "etc/hostname")).read() == "tuxling-0001\n"
      and "mobian:$6$" in open(os.path.join(m, "etc/shadow")).read()
      and key in open(os.path.join(m, "root/.ssh/authorized_keys")).read())
check("new: the phone did not come back for the update: warning, rc 0", "WARNING: Update: the USB network of the phone did not come up" in out, out)
prot = [os.path.join(dp, f) for dp, _, fs in os.walk(os.path.join(W, "neu.arbeit")) for f in fs if f.startswith("log-")]
check("new: PIN neither in the output nor in the log", prot != [] and "4711" not in out
      and all("4711" not in open(f, errors="ignore").read() for f in prot))
g = subprocess.run([os.path.join(W, "bin/lisbon-gpt"), "--geraet", t.lu, "zeigen"], capture_output=True, text=True,
                   env=dict(os.environ, LISBON_GPT_BS="512")).stdout
check("new: userdata 3 GiB", "userdata_bytes=%d" % (3 << 30) in g, g)
sdb = os.path.join(W, "sicherung", "TEST0001")
sd = ([os.path.join(sdb, d) for d in os.listdir(sdb) if os.path.isdir(os.path.join(sdb, d))] or [sdb])[0] if os.path.isdir(sdb) else sdb
sums = open(os.path.join(sd, "SHA256SUMS")).read() if os.path.exists(os.path.join(sd, "SHA256SUMS")) else ""
check("new: backup of tee, dtbo, vendor_boot, lk, rootfs once each in the folder of the serial, run with SHA256SUMS only",
      all("  ../%s-" % n in sums for n in ("tee", "dtbo", "vendor_boot", "lk", "rootfs")) and os.listdir(sd) == ["SHA256SUMS"]
      and "  ../tee-%s.img" % sha(t.devs["tee_a"]) not in sums
      and subprocess.run(["sha256sum", "-c", "--quiet", "SHA256SUMS"], cwd=sd).returncode == 0, sums)
lk_vorher = "lk-%s.img" % hashlib.sha256(hashlib.sha256(b"lka").digest() * 128 + b"\0" * (SIZES["lk"] - 4096)).hexdigest()
check("new: lk_a (content before the write) as lk-<sha256>.img, only referenced in the run",
      sorted(f for f in os.listdir(sdb) if f.startswith("lk")) == [lk_vorher]
      and "../" + lk_vorher in sums, sums)
check("new: everything write-protected again", t.all_ro())

# ---- repair in the running installer image, without calibrations and without backup
open(t.ziel, "wb").write(b"alt")
rc, out, fb = lauf("reparieren", t, "image", LK, ["repair", "--boot", boot, "--stock", STOCK, "--no-calibrations", "--yes"])
vb = open(t.devs["vendor_boot_a"], "rb").read(4096).split(b"\0")[0].decode(errors="replace")
check("repair: rc 0, root file system stays, vendor_boot without calibration components",
      rc == 0 and open(t.ziel, "rb").read() == b"alt" and "kamera-tunings" not in vb and "firmware-funk" in vb, out)
check("repair: the warning names the parts concerned", "without calibrations" in out and "Camera" in out, out)
stock_lk = os.path.join(STOCK, "lk.img")
bf = fb_befehle(fb)
i_lk = [b[:2] for b in bf].index(["flash", "lk_a"]) if ["flash", "lk_a"] in [b[:2] for b in bf] else -1
check("repair: lk_a = stock lk, last, not read before without a backup",
      sha(t.devs["lk_a"], os.path.getsize(stock_lk)) == sha(stock_lk) and flash_folge(fb)[-1:] == ["lk_a"] and i_lk >= 0
      and not any(len(b) > 2 and b[:2] in (["oem", "lesen"], ["oem", "pruefsumme"]) and b[2] == "lk_a" for b in bf[:i_lk]), bf)
check("repair: slot b unchanged", {p: sha(f) for p, f in t.devs.items() if p.endswith("_b")} == vorher_b)

# ---- own images that must stop the run
fremd = os.path.join(W, "fw-fremd"); os.makedirs(fremd)
shutil.copy(lk_eigen, os.path.join(fremd, "lk.img"))
open(os.path.join(fremd, "bekannt.txt"), "w").write("lk %s S3RLS32.114-25-3 andere Fassung\n" % sha(lk_eigen))
lk_a_vorher = sha(t.devs["lk_a"])
rc, out, fb = lauf("fremde-fassung", t, "image", LK, ["repair", "--boot", boot, "--stock", STOCK, "--no-calibrations",
                                                     "--firmware", fremd, "--yes"])
check("own lk of another version: rc 4, nothing written", rc == 4 and flash_folge(fb) == [] and "kopieren" not in fb
      and "S3RLS32.114-25-3" in out and sha(t.devs["lk_a"]) == lk_a_vorher, out)
unbek = os.path.join(W, "fw-unbekannt"); os.makedirs(unbek)
open(os.path.join(unbek, "gz.img"), "wb").write(os.urandom(5000))
rc, out, fb = lauf("unbekannt", None, "lk", LK, ["install", "--slot", "a", "--installer-image", inst, "--boot", boot,
                                                "--rootfs", rootfs, "--firmware", unbek, "--yes"])
check("unknown own image: rc 4 before the first write", rc == 4 and "FLASH" not in fb and "gz.img" in out and "unknown" in out, out)
check("stop report: nothing written, recommendation, the commands to go back",
      "Written: nothing. The phone is unchanged." in out and "Recommendation: nothing was written" in out
      and "back-to-android" in out and "back-to-bootloader" in out, out)
os.remove(os.path.join(unbek, "gz.img"))
open(os.path.join(unbek, "boot.img"), "wb").write(b"x")
rc, out, fb = lauf("unbekannt-boot", None, "lk", LK, ["install", "--slot", "a", "--installer-image", inst, "--boot", boot,
                                                     "--rootfs", rootfs, "--firmware", unbek, "--yes"])
check("boot.img in the firmware folder: rc 4 (not a firmware partition)", rc == 4 and "FLASH" not in fb and "not a firmware partition" in out, out)

# ---- backup twice: lk once per content
s2 = os.path.join(W, "sicherung2")
for n in ("sichern-1", "sichern-2"):
    rc, out, fb = lauf(n, t, "image", LK, ["backup", "--backup", s2, "--backup-partitions", "lk,tee,vendor_boot,rootfs"])
    check(n + ": rc 0", rc == 0, out)
    if n == "sichern-1":
        lesen1 = sum(1 for b in fb_befehle(fb) if b[:2] == ["oem", "lesen"])
lesen2 = sum(1 for b in fb_befehle(fb) if b[:2] == ["oem", "lesen"])
s2 = os.path.join(s2, "TEST0001")
dateien = sorted(f for f in os.listdir(s2) if os.path.isfile(os.path.join(s2, f)))
laeufe = [d for d in os.listdir(s2) if os.path.isdir(os.path.join(s2, d))]
check("backup twice: one file per content, nothing read the second time, checksums of both runs match",
      dateien == sorted(["lk-%s.img" % sha(t.devs["lk_a"]), "tee-%s.img" % sha(t.devs["tee_a"]),
                         "vendor_boot-%s.img" % sha(t.devs["vendor_boot_a"])] + [f for f in dateien if f.startswith("rootfs-")])
      and len([f for f in dateien if f.startswith("rootfs-")]) == 1 and lesen1 > 0 and lesen2 == 0
      and len(laeufe) == 2 and out.count("same content already") == 4
      and all(subprocess.run(["sha256sum", "-c", "--quiet", "SHA256SUMS"], cwd=os.path.join(s2, d)).returncode == 0 for d in laeufe),
      (dateien, laeufe, lesen1, lesen2, out))

# ---- default backup: the device-specific partitions (utagsBackup with an upper case letter as well)
s3 = os.path.join(W, "sicherung3")
rc, out, fb = lauf("sichern-geraet", t, "image", LK, ["backup", "--backup", s3])
d3 = os.path.join(s3, "TEST0001")
f3 = sorted(f for f in os.listdir(d3) if os.path.isfile(os.path.join(d3, f))) if os.path.isdir(d3) else []
check("backup default: device partitions nvdata and utagsBackup, no slot firmware, userdata/super/flashinfo left out",
      rc == 0 and f3 == sorted(["nvdata-%s.img" % sha(t.devs["nvdata"]), "utagsBackup-%s.img" % sha(t.devs["utagsBackup"])]), (f3, out))

# ---- tuxling package (built by the tuxling repository), installer image to replace
ap = os.path.join(W, "ap")
os.makedirs(os.path.join(ap, "out/TEST/img")); os.makedirs(os.path.join(ap, "out/TEST/mobian")); os.makedirs(os.path.join(ap, "out/INST/img"))
inst2 = os.path.join(ap, "out/INST/img/boot-INST-installer.img")
bootimg(inst2, "console=null lisbon.installer", os.urandom(210000))
open(os.path.join(ap, "out/INST/BUILDINFO"), "w").write("stand=INST abc kernel=K1 built=2030-01-01T00:00:00Z\n")
shutil.copy(boot, os.path.join(ap, "out/TEST/img/boot-TEST-mainline-mobian.img"))
rootfs2 = os.path.join(ap, "out/TEST/mobian/mobian-rootfs-TEST.tar.gz")
with open(rootfs2, "wb") as f:
    f.write(b"\x1f\x8b" + os.urandom(3 * M))
r = subprocess.run(["sh", os.path.join(TUXLING, "build/tuxling-paket.sh"), "TEST", "--installer", "INST"],
                   env=dict(os.environ, TUXLING_ARBEITSPLATZ=ap), capture_output=True, text=True)
pkg = os.path.join(ap, "out/TEST/tuxling-lisbon-TEST.zip")
check("tuxling-paket.sh builds tuxling-lisbon-TEST.zip", r.returncode == 0 and os.path.isfile(pkg), r.stdout + r.stderr)
rc, out, fb = lauf("paket-pruefen", t, "image", LK, ["check", "--tuxling", pkg])
check("check --tuxling: package recognised", rc == 0 and "File: tuxling package: tuxling TEST: installer image INST, boot image" in out, out)
open(t.ziel, "wb").write(b"alt")
rc, out, fb = lauf("paket", t, "image", LK, ["install", "--tuxling", pkg, "--stock", STOCK, "--no-calibrations", "--no-upgrade", "--yes"])
lkz = [z for z in fb.splitlines() if z.split(" ")[0] in ("FLASH", "AKTIV", "ERASE")]
check("package: the running installer image is not the chosen one: replaced through the bootloader",
      rc == 0 and "it is replaced" in out and lkz[:1] == ["FLASH boot_a %s %d" % (sha(inst2), os.path.getsize(inst2))], (lkz, out))
check("package: root file system from the zip byte for byte, boot_a = boot image of the package",
      sha(t.ziel) == sha(rootfs2) and sha(t.devs["boot_a"], os.path.getsize(boot)) == sha(boot), out)
# ---- keyhold is set up on the phone: its PIN stays, whatever is given
def schatten():
    return open(os.path.join(m, "etc/shadow")).read()
s0 = schatten()
os.makedirs(os.path.join(m, "var/lib/keyhold/accounts"))
open(os.path.join(m, "var/lib/keyhold/accounts/1000"), "w").close()
args = ["install", "--tuxling", pkg, "--stock", STOCK, "--no-calibrations", "--no-upgrade", "--pin-file", os.path.join(W, "pin"), "--yes"]
rc, out, fb = lauf("keyhold-pin", t, "image", LK, args)
check("keyhold: only a PIN given: the PIN stays, all steps done", rc == 0 and schatten() == s0 and "Your PIN stays as it is. The given one" in out
      and ["oem", "einstellungen"] not in fb_befehle(fb), out)
rc, out, fb = lauf("keyhold-name", t, "image", LK, args + ["--name", "tuxling-0002"])
check("keyhold: the other settings are written", rc == 0 and schatten() == s0 and open(os.path.join(m, "etc/hostname")).read() == "tuxling-0002\n", out)
os.remove(os.path.join(m, "var/lib/keyhold/accounts/1000"))
rc, out, fb = lauf("keyhold-weg", t, "image", LK, args)
check("without keyhold the PIN is set as before", rc == 0 and schatten() != s0 and "Your PIN stays" not in out, out)
kaputt = os.path.join(W, "kaputt.zip")
shutil.copy(pkg, kaputt)
with open(kaputt, "r+b") as f:
    f.seek(os.path.getsize(kaputt) - 1000 - 22)
    f.write(b"X")
rc, out, fb = lauf("paket-kaputt", t, "image", LK, ["install", "--tuxling", kaputt, "--stock", STOCK, "--no-calibrations", "--yes"])
check("damaged package: rc 4 before the first write in the installer image (only the installer image replaced)",
      rc == 4 and "damaged" in out and [x for x in flash_folge(fb) if x != "boot_a"] == [] and "kopieren" not in fb, out)
rc, out, fb = lauf("paket-und-datei", t, "image", LK, ["install", "--tuxling", pkg, "--boot", boot, "--yes"])
check("--tuxling with --boot: rc 2", rc == 2 and "not both" in out, out)
rc, out, fb = lauf("nach-installation", t, "lk", LK, ["check", "--json", "--work", os.path.join(W, "neu.arbeit")])
j = json.loads(out) if rc == 0 and out.strip().startswith("{") else {}
check("check after the installation: slot a tuxling (recorded boot image), proposal a without warnings",
      j.get("slots", {}).get("a", {}).get("content") == "tuxling" and j["proposal"]["target"] == "a" and j["proposal"]["warnings"] == [], out)
rc, out, fb = lauf("vorschlag", t, "lk", LK, ["install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs,
                                               "--work", os.path.join(W, "neu.arbeit")], stdin="n\n")
check("install without --slot takes the proposal (slot a) and asks", rc == 5 and "Installation on slot a" in out and "FLASH" not in fb, out)
rc, out, fb = lauf("zu-android", t, "lk", LK.replace("current-slot: b", "current-slot: a"), ["back-to-android", "--erase-userdata"])
lkz = [z for z in fb.splitlines() if z.split(" ")[0] in ("FLASH", "AKTIV", "ERASE")]
check("back-to-android: Android slot b found by checksums, userdata erased, slot b active",
      rc == 0 and lkz == ["ERASE metadata", "ERASE userdata", "AKTIV b"], (lkz, out))
s25 = os.path.join(W, "stock-25-3"); os.makedirs(s25)
open(os.path.join(s25, "flashfile.xml"), "w").write(open(os.path.join(STOCK, "flashfile.xml")).read().replace("S3RLS32.114-25-13", "S3RLS32.114-25-3"))
rc, out, fb = lauf("stock-25-3", t, "lk", LK, ["check", "--stock", s25])
check("check --stock of version 25-3: named, only 25-13 supported", rc == 2 and "stock package S3RLS32.114-25-3 found, only "
      + FASSUNG + " is supported" in out, out)

# ---- installer image: lk from the other slot, never to the other slot
ziel = "tcp:127.0.0.1:%d" % t.port
lk_b = sha(t.devs["lk_b"])
r = subprocess.run(["fastboot", "-s", ziel, "oem", "kopieren", "lk", "4096", sha(t.devs["lk_b"], 4096)], capture_output=True, text=True)
check("oem kopieren lk: lk_b -> lk_a", r.returncode == 0 and sha(t.devs["lk_a"], 4096) == sha(t.devs["lk_b"], 4096), r.stderr)
r = subprocess.run(["fastboot", "-s", ziel, "flash", "lk_b", lk_eigen], capture_output=True, text=True)
check("flash lk_b refused, lk_b unchanged", r.returncode != 0 and sha(t.devs["lk_b"]) == lk_b and "own slot" in r.stderr, r.stderr)
check("slot b unchanged after all runs", {p: sha(f) for p, f in t.devs.items() if p.endswith("_b")} == vorher_b)
rc, out, fb = lauf("falscher-slot", t, "image", LK, ["repair", "--slot", "b", "--boot", boot, "--stock", STOCK, "--yes"])
check("wrong slot: rc 2, hint to reboot-bootloader", rc == 2 and "reboot-bootloader" in out, out)
rc, out, fb = lauf("inhalt", t, "image", LK, ["content", "--json"])
check("content --json", rc == 0 and '"slot"' in out and '"installer_image": true' in out.replace('":true', '": true'), out)
t.stop()

rc, out, fb = lauf("gesperrt", None, "lk", LK.replace("flashing_unlocked", "flashing_locked"),
                   ["install", "--slot", "a", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs, "--yes"])
check("locked: rc 4, nothing written", rc == 4 and "FLASH" not in fb and "unlock" in out, out)
rc, out, fb = lauf("nein", None, "lk", LK, ["install", "--slot", "a", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs], stdin="n\n")
check("not confirmed: rc 5, nothing written", rc == 5 and "FLASH" not in fb, out)
rc, out, fb = lauf("ja-ohne-slot", None, "lk", LK, ["install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs, "--yes"])
check("--yes without --slot: rc 2", rc == 2 and "FLASH" not in fb, out)
rc, out, fb = lauf("ohne-slot", None, "lk", LK, ["install", "--installer-image", inst, "--boot", boot, "--rootfs", rootfs])
check("without --slot in the bootloader: rc 2, no proposal", rc == 2 and "FLASH" not in fb and "--slot a|b missing" in out, out)
rc, out, fb = lauf("name", None, "lk", LK, ["install", "--slot", "a", "--installer-image", inst, "--boot", boot,
                                           "--rootfs", rootfs, "--pin-file", "-", "--name", "Falsch Name", "--yes"], stdin="1234\n")
check("invalid name: rc 2 before the first write", rc == 2 and "FLASH" not in fb, out)
rc, out, fb = lauf("entsperrdaten", None, "lk", LK, ["unlock-data"])
check("unlock-data", rc == 0 and out.strip().endswith("3A85420784593916#5A593232434A43"), out)
rc, out, fb = lauf("pruefen", None, "lk", LK, ["check"])
check("check in the bootloader without checksums: no proposal", rc == 0 and "S3RLS32.114-25-13" in out and "Proposal" not in out
      and "not known" in out and "a bootable, successful, b bootable, successful" in out, out)
sys.exit(0 if ok else 1)
PYEOF
echo "Checks: $fehler groups with errors"
[ $fehler = 0 ]
