import lighthouse from 'lighthouse';
import { chromium } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';

async function main() {
  const browser = await chromium.launch({
    executablePath: 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    headless: true,
    args: ['--remote-debugging-port=19222', '--no-sandbox', '--disable-gpu'],
  });

  try {
    const context = await browser.newContext({ viewport: { width: 1280, height: 800 } });
    const page = await context.newPage();

    // 1. Audit trang /login trước
    const lhrLogin = await lighthouse('http://127.0.0.1:15173/login', {
      port: 19222,
      onlyCategories: ['accessibility', 'best-practices'],
      output: 'json',
      logLevel: 'error',
    });

    // 2. Đăng ký 1 tài khoản tạm trên QA DB để lấy phiên hợp lệ audit /today & /connect
    const ts = Date.now().toString().slice(-6);
    await page.goto('http://127.0.0.1:15173/register');
    await page.fill('#reg-username', `lh_${ts}`);
    await page.fill('#reg-email', `lh_${ts}@qa.local`);
    await page.fill('#reg-displayName', `LH User ${ts}`);
    await page.fill('#reg-age', '24');
    await page.selectOption('#reg-gender', 'MALE');
    await page.selectOption('#reg-interestedIn', 'ALL');
    await page.fill('#reg-interests', 'coding,coffee');
    await page.fill('#reg-bio', 'Lighthouse audit session profile description >= 20 chars');
    await page.fill('#reg-password', 'password123');
    await page.click('button[type="submit"]');
    await page.waitForURL('**/today');

    // Audit các trang đã đăng nhập (Lighthouse cùng port dùng disableStorageReset để giữ JWT session!)
    const lhrToday = await lighthouse('http://127.0.0.1:15173/today', {
      port: 19222,
      onlyCategories: ['accessibility'],
      disableStorageReset: true,
      output: 'json',
      logLevel: 'error',
    });
    const lhrConnect = await lighthouse('http://127.0.0.1:15173/connect', {
      port: 19222,
      onlyCategories: ['accessibility'],
      disableStorageReset: true,
      output: 'json',
      logLevel: 'error',
    });
    const lhrProfile = await lighthouse('http://127.0.0.1:15173/profile', {
      port: 19222,
      onlyCategories: ['accessibility'],
      disableStorageReset: true,
      output: 'json',
      logLevel: 'error',
    });

    const summarize = (name, runnerRes) => {
      const cat = runnerRes.lhr.categories.accessibility;
      const failedAudits = Object.values(runnerRes.lhr.audits)
        .filter((a) => a.score !== null && a.score < 1 && a.scoreDisplayMode !== 'notApplicable')
        .map((a) => ({ id: a.id, title: a.title, score: a.score }));
      return {
        route: name,
        accessibilityScore: Math.round((cat?.score || 0) * 100),
        failedAudits,
      };
    };

    const report = {
      timestamp: new Date().toISOString(),
      pages: [
        summarize('/login', lhrLogin),
        summarize('/today', lhrToday),
        summarize('/connect', lhrConnect),
        summarize('/profile', lhrProfile),
      ],
    };

    const outPath = path.resolve(process.cwd(), '../results/group_i_lighthouse.json');
    fs.writeFileSync(outPath, JSON.stringify(report, null, 2), 'utf-8');
    console.log('LIGHTHOUSE_SUMMARY=', JSON.stringify(report));
  } finally {
    await browser.close();
  }
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
