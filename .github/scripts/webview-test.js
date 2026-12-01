// Drives the app's WebView on the emulator through Chrome DevTools and records what happens.
const { chromium } = require('playwright-core');
const { execSync } = require('child_process');
const fs = require('fs');
const sh = c => execSync(c, { encoding: 'utf8' }).trim();
const wait = ms => new Promise(r => setTimeout(r, ms));
const out = [];
const log = (...a) => { const s = a.join(' '); console.log(s); out.push(s); };
const shot = n => { try { execSync(`adb exec-out screencap -p > shots/${n}.png`); } catch (e) { log('screenshot failed', n); } };
const save = () => fs.writeFileSync('shots/results.txt', out.join('\n') + '\n');
const bar = async p => ((await p.textContent('#appbar')) || '').replace(/\s+/g, ' ').trim().slice(0, 40);

(async () => {
  let sock = '';
  for (let i = 0; i < 40 && !sock; i++) {
    const m = sh('adb shell cat /proc/net/unix').match(/@(webview_devtools_remote_\d+)/);
    if (m) sock = m[1]; else await wait(1000);
  }
  if (!sock) throw new Error('WebView debug socket not found');
  sh(`adb forward tcp:9222 localabstract:${sock}`);
  const browser = await chromium.connectOverCDP('http://127.0.0.1:9222');
  const ctx = browser.contexts()[0];
  const page = ctx.pages().find(p => /localhost/.test(p.url())) || ctx.pages()[0];
  await wait(2500);
  log('1. App started:', page.url());
  log('   Native app:', await page.evaluate(() => !!(window.Capacitor && window.Capacitor.isNativePlatform())));
  log('   Native HTTP active:', await page.evaluate(() => typeof window.CapacitorWebFetch === 'function'));
  log('   Screen:', await bar(page), '|', await page.$$eval('.docrow', r => r.length), 'data sheet rows');
  shot('01_documents');

  await page.click('[data-act="tab"][data-arg="sys"]'); await wait(800);
  shot('02_my_systems');
  await page.fill('#lv-tenant', 'emulator-test');
  await page.fill('#lv-user', 'test');
  await page.fill('#lv-pw', 'not-a-real-password');
  await page.click('[data-act="liveSignIn"]');
  await page.waitForSelector('.errbox', { timeout: 30000 }).catch(() => {});
  const ans = await page.textContent('.errbox').catch(() => null);
  log('2. SDDB live, sign-in with a made-up account:', (ans || 'no answer').trim());
  shot('03_sddb_answer');

  await page.click('[data-act="demoStart"]'); await wait(500);
  await page.click('[data-act="signIn"]'); await wait(800);
  await page.click('[data-act="openDev"]'); await wait(800);
  const b1 = await bar(page);
  sh('adb shell input keyevent 4'); await wait(1000);
  const b2 = await bar(page);
  log('3. Back button:', JSON.stringify(b1), '->', JSON.stringify(b2));
  shot('04_after_back');

  await page.click('[data-act="tab"][data-arg="docs"]'); await wait(600);
  await page.click('.docrow a.linkrow'); await wait(6000);
  shot('05_data_sheet');
  const top = sh('adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" || true');
  log('4. Data sheet opened in:', top.replace(/\s+/g, ' '));
  sh('adb shell input keyevent 4'); await wait(2000);
  log('   Back in the app:', await bar(page).catch(() => 'not visible'));
  shot('06_back_in_app');
  save();
  await browser.close().catch(() => {});
})().catch(e => { log('TEST ERROR:', e.message); save(); process.exit(1); });
