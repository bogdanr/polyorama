"""Pictures of the web page for the README and the site, from the demo homes.   python3 ui.py <out dir> [name …]"""
import base64, os, shutil, sys
import demohome

# name: home, page, width, height, phone?, scale
SHOTS = {
    'phone-one': ('one', 'home/overview', 390, 844, True), 'phone-house': ('house', 'home/overview', 390, 844, True),
    'phone-remote': ('living', 'remote/control', 390, 844, True), 'phone-library': ('living', 'library/browse', 390, 844, True),
    'desk-one': ('one', 'home/overview', 1280, 800, False), 'desk-house': ('house', 'home/overview', 1280, 800, False),
    'desk-layout': ('house', 'room/layout', 1280, 800, False), 'desk-plan': ('house', 'room/plan', 1440, 900, False), 'plan': ('house', '/planner/index.html', 1440, 900, False),
    'desk-sound': ('house', 'room/sound', 1280, 900, False), 'desk-pad': ('house', 'settings/connections', 1280, 900, False),
    'desk-library': ('house', 'library/browse', 1280, 900, False),
}


def main():
    out = sys.argv[1]; names = sys.argv[2:] or list(SHOTS); os.makedirs(out, exist_ok=True)
    for home in demohome.HOMES:
        mine = [n for n in names if SHOTS[n][0] == home]
        if not mine: continue
        run, base = demohome.start(home); p, c, prof = run.browser()
        try:
            for n in mine:
                _, page, w, h, phone = SHOTS[n]
                if page[0] == '/': c.log = []; c.open(base + page, w, h, phone); c.pump(8); info, bad = {'hash': page}, run.problems(c.log)
                else: info, bad = run.visit(c, base, page, w, h, phone, 3.5)
                c.call('Emulation.setDeviceMetricsOverride', {'width': w, 'height': h, 'deviceScaleFactor': 2, 'mobile': phone}); c.pump(1)
                # Left out of the pictures: the lock's button and the desktop browser's scrollbars.
                c.eval("(s => { s.textContent = '.adultbtn{display:none!important}*{scrollbar-width:none!important}'; document.head.append(s) })(document.createElement('style'))"); c.pump(1)
                png = c.call('Page.captureScreenshot', {'format': 'png'})['data']
                open(os.path.join(out, n + '.png'), 'wb').write(base64.b64decode(png)); print(n, info and info['hash'], bad[:2])
        finally:
            p.terminate(); shutil.rmtree(prof, ignore_errors=True)


main()
