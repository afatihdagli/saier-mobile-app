// Drives the app's WebView on the emulator through Chrome DevTools and records what happens.
const { _android: android } = require('playwright-core');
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
  shot('00_launch');
  const [device] = await android.devices({ omitDriverInstall: true });
  if (!device) throw new Error('no Android device found');
  const webview = await device.webView({ pkg: 'eu.saier.mobile.concept' }, { timeout: 60000 });
  const page = await webview.page();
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

  const { SDDB_TENANT: T, SDDB_USER: U, SDDB_PASSWORD: PW } = process.env;
  if (T && U && PW) {
    const settle = async () => { for (let i = 0; i < 60; i++) { if (!(await page.$('.spin'))) return; await wait(500); } };
    const err = async () => ((await page.textContent('.errbox').catch(() => '')) || '').trim();
    await page.fill('#lv-tenant', T); await page.fill('#lv-user', U); await page.fill('#lv-pw', PW);
    await page.click('[data-act="liveSignIn"]');
    for (let i = 0; i < 60 && !(await page.$('.livebar')) && !(await page.$('.errbox')); i++) await wait(500);
    await settle();
    if (await page.$('.livebar')) {
      const n = await page.$$eval('[data-act="liveDev"]', r => r.length);
      const kpi = await page.$$eval('.kpi', k => k.map(x => x.innerText.replace(/\s+/g, ' ').trim()).join(' | '));
      log('2b. SDDB live with the real account: signed in,', n, 'installations listed |', kpi, '|', await err() || 'no error');
      shot('07_live_installations');
      if (n) {
        await page.click('[data-act="liveDev"]'); await wait(500); await settle();
        log('    Installation:', await bar(page), '| Status:', (await err()) || 'loaded');
        shot('08_live_status');
        for (const [t, nm] of [['wash', '09_live_washes'], ['alarm', '10_live_alarms'], ['cost', '11_live_costs'], ['info', '12_live_details']]) {
          await page.click(`[data-act="ldevTab"][data-arg="${t}"]`); await wait(500); await settle();
          const k = await page.$$eval('.kpi', k => k.map(x => x.innerText.replace(/\s+/g, ' ').trim()).join(' | ')).catch(() => '');
          log(`    ${t}:`, (await err()) || 'loaded', k ? '| ' + k : '');
          shot(nm);
        }
        sh('adb shell input keyevent 4'); await wait(800);
      }
      await page.click('[data-act="liveOut"]'); await wait(800);
      log('    Signed out:', await bar(page));
    } else log('2b. SDDB live with the real account: NOT signed in:', await err());
  } else log('2b. SDDB live with a real account: skipped (no SDDB secrets in the repository)');

  await page.click('[data-act="demoStart"]'); await wait(500);
  await page.click('[data-act="signIn"]'); await wait(800);
  await page.click('[data-act="openDev"]'); await wait(800);
  const b1 = await bar(page);
  await page.evaluate(() => document.activeElement && document.activeElement.blur()); await wait(800);
  const kb = /mInputShown=true/.test(sh('adb shell dumpsys input_method'));
  if (kb) { sh('adb shell input keyevent 111'); await wait(800); }
  sh('adb shell input keyevent 4'); await wait(1000);
  const b2 = await bar(page);
  log('3. Back button:', JSON.stringify(b1), '->', JSON.stringify(b2));
  shot('04_after_back');

  await page.click('[data-act="tab"][data-arg="docs"]'); await wait(600);
  await page.click('.docrow a.linkrow', { noWaitAfter: true }); await wait(6000);
  shot('05_data_sheet');
  const top = sh('adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" || true');
  log('4. Data sheet opened in:', top.replace(/\s+/g, ' '));
  sh('adb shell input keyevent 4'); await wait(2000);
  log('   Back in the app:', await bar(page).catch(() => 'not visible'));
  shot('06_back_in_app');
  save();
  await device.close().catch(() => {});
})().catch(e => { log('TEST ERROR:', e.message); save(); process.exit(1); });
