// Drives the app's WebView on the emulator (Playwright Android) and records what happens.
const { _android: android } = require('playwright-core');
const { execSync } = require('child_process');
const fs = require('fs');
const sh = c => execSync(c, { encoding: 'utf8', timeout: 30000 }).trim();
const wait = ms => new Promise(r => setTimeout(r, ms));
const out = [];
const log = (...a) => { const s = a.join(' '); console.log(s); out.push(s); };
const shot = n => { try { execSync(`adb exec-out screencap -p > shots/${n}.png`, { timeout: 30000 }); } catch (e) { log('screenshot failed', n); } };
const save = () => fs.writeFileSync('shots/results.txt', out.join('\n') + '\n');
const bar = async p => ((await p.textContent('#appbar')) || '').replace(/\s+/g, ' ').trim().slice(0, 50);
const until = async (p, fn, ms) => { for (let i = 0; i < ms / 250; i++) { if (await p.evaluate(fn).catch(() => false)) return true; await wait(250); } return false; };

(async () => {
  shot('00_launch');
  const [device] = await android.devices({ omitDriverInstall: true });
  if (!device) throw new Error('no Android device found');
  const webview = await device.webView({ pkg: 'eu.saier.mobile.concept' }, { timeout: 60000 });
  const page = await webview.page();
  await wait(2500);
  log('1. App started:', page.url(), '| native', await page.evaluate(() => !!(window.Capacitor && window.Capacitor.isNativePlatform())), '| title', await page.title());
  if (await page.$('#langov.on')) { log('   Language chooser shown on first start: true'); await page.click('#langov [data-arg="en"]'); await wait(800); }
  const gate = await page.$('#terms.on');
  log('   Terms gate shown on first start:', !!gate);
  if (gate) {
    shot('00b_terms');
    await page.check('#termsChk');
    await page.click('#termsGo');
    await wait(1000);
    log('   Terms accepted, gate closed:', await page.evaluate(() => !document.querySelector('#terms.on')));
  }
  log('   Documents:', await bar(page), '|', await page.$$eval('[data-act="openProd"]', r => r.length), 'products');
  shot('01_documents');

  // data sheet: save natively from saier.eu, then open in the app with PDF.js
  await page.click('[data-act="openProd"]'); await wait(800);
  await page.click('[data-act="pdfSave"]');
  const saved = await until(page, () => !!document.querySelector('.dlb.done'), 30000);
  log('2. Data sheet saved on the phone:', saved, '|', ((await page.textContent('.rows .row .s').catch(() => '')) || '').trim());
  shot('02_product_saved');
  await page.click('.dlb.done');
  const drawn = await until(page, () => document.querySelectorAll('#pdfPages canvas').length > 0, 30000);
  await wait(1500);
  log('   Opened in the app:', drawn, '|', await page.$$eval('#pdfPages canvas', c => c.length), 'page(s) drawn |', ((await page.textContent('#pdfPages').catch(() => '')) || '').replace(/\s+/g, ' ').trim().slice(0, 120));
  shot('03_pdf_viewer');
  sh('adb shell input keyevent 4'); await wait(800); sh('adb shell input keyevent 4'); await wait(800);
  log('   Back on:', await bar(page));
  await wait(1500);
  const pub = sh('adb shell "ls -la \'/sdcard/Documents/MPX Assist/Data sheets/\' 2>&1"');
  log('   In Files (Documents/MPX Assist/Data sheets):', pub.split('\n').filter(l => /\.pdf/.test(l)).map(l => l.replace(/^.*\d\d:\d\d /, '')).join(', ') || pub.slice(0, 160));
  shot('04_docs_saved_first');

  // service: the USB plugin answers (no adapter on the emulator)
  await page.click('[data-act="tab"][data-arg="svc"]'); await wait(600);
  await page.click('[data-act="usbConnect"]');
  await until(page, () => !!document.querySelector('.errbox') || !!document.querySelector('.devhead'), 15000);
  log('4. Service, Connect without an adapter:', ((await page.textContent('.errbox').catch(() => 'no message')) || '').trim());
  shot('07_service');
  await page.click('[data-act="wifiConnect"]');
  await wait(1000);
  await until(page, () => !!document.querySelector('.errbox') && !document.querySelector('.spin'), 60000);
  log('   Wi-Fi connect (emulator network, no SCoM):', ((await page.textContent('.errbox').catch(() => 'no message')) || '').trim());
  await page.click('[data-act="diag"]'); await wait(600);
  log('   Diagnostics log:', ((await page.$$eval('.ulog', r => r.slice(0, 4).map(x => x.innerText.replace(/\s+/g, ' ')).join(' | ')).catch(() => '')) || '').slice(0, 400));
  shot('07b_diagnostics');
  await page.evaluate(() => { const b = document.querySelector('#sheet [data-act="closeSheet"]'); if (b) b.click(); }); await wait(400);

  // SDDB live: server reached?
  await page.click('[data-act="tab"][data-arg="sys"]'); await wait(800);
  log('5. Sample data offered in the app:', !!(await page.$('[data-act="demoStart"]')));
  await page.fill('#lv-tenant', 'emulator-test'); await page.fill('#lv-user', 'test'); await page.fill('#lv-pw', 'not-a-real-password');
  await page.click('[data-act="liveSignIn"]');
  await page.waitForSelector('.errbox', { timeout: 30000 }).catch(() => {});
  log('   SDDB live, made-up account:', ((await page.textContent('.errbox').catch(() => null)) || 'no answer').trim());
  shot('08_sddb_answer');

  save();
  // videos (late: the emulator's software GPU has died during playback once)
  await page.click('[data-act="tab"][data-arg="docs"]'); await wait(600);
  await page.click('[data-act="libTab"][data-arg="videos"]'); await wait(800);
  shot('05_videos');
  // no video element here: even loading the metadata starts the emulator's software H.264 decoder, which takes the whole emulator down
  const vf = await page.evaluate(async () => { const el = document.querySelector('[data-act="openVideo"][data-arg="V06"]'); let size = 'not checked'; try { const r = await fetch('media/MPX_V06_Calibration_EN.mp4', { method: 'HEAD' }); size = r.status + ' ' + (r.headers.get('content-length') || '?') + ' bytes'; } catch (e) { size = 'fetch failed: ' + e.message; } return (el ? 'listed' : 'not listed') + ', file ' + size; });
  log('3. Video V06:', vf);
  await page.click('[data-act="libTab"][data-arg="docs"]'); await wait(500);
  await page.click('[data-act="tab"][data-arg="sys"]'); await wait(800);

  // back button: from My systems to Documents, then exit
  await page.evaluate(() => document.activeElement && document.activeElement.blur()); await wait(600);
  if (/mInputShown=true/.test(sh('adb shell dumpsys input_method'))) { sh('adb shell input keyevent 111'); await wait(800); }
  const b1 = await bar(page); sh('adb shell input keyevent 4'); await wait(1000);
  log('6. Back button:', JSON.stringify(b1), '->', JSON.stringify(await bar(page)));
  save();
  await device.close().catch(() => {});
})().catch(e => { log('TEST ERROR:', e.message); save(); process.exit(1); });
