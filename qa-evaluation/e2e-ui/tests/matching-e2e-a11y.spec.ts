import { test, expect, BrowserContext, Page } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';
import * as fs from 'fs';
import * as path from 'path';

const RESULTS_DIR = path.resolve(__dirname, '../../results');

async function registerUserViaUi(
  page: Page,
  opts: {
    username: string;
    email: string;
    displayName: string;
    age: number;
    gender: 'MALE' | 'FEMALE' | 'OTHER';
    interestedIn: 'ALL' | 'FEMALE' | 'MALE';
    interests: string;
    bio: string;
    password: string;
  }
) {
  await page.goto('/register');
  await page.fill('#reg-username', opts.username);
  await page.fill('#reg-email', opts.email);
  await page.fill('#reg-displayName', opts.displayName);
  await page.fill('#reg-age', String(opts.age));
  await page.selectOption('#reg-gender', opts.gender);
  await page.selectOption('#reg-interestedIn', opts.interestedIn);
  await page.fill('#reg-interests', opts.interests);
  await page.fill('#reg-bio', opts.bio);
  await page.fill('#reg-password', opts.password);
  await page.click('button[type="submit"]');
  await page.waitForURL('**/today');
}

async function runAxeAndTouchTargetAudit(page: Page, routeName: string) {
  const axeRes = await new AxeBuilder({ page }).analyze();
  const seriousOrCritical = axeRes.violations.filter(
    (v) => v.impact === 'critical' || v.impact === 'serious'
  );
  const allViolations = axeRes.violations.map((v) => ({
    id: v.id,
    impact: v.impact,
    description: v.description,
    nodesCount: v.nodes.length,
    targets: v.nodes.slice(0, 3).map((n) => n.target),
  }));

  // Kiểm tra kích thước vùng chạm tối thiểu >= 44px cho các nút chính / tab
  const touchAudit = await page.evaluate(() => {
    const els = Array.from(
      document.querySelectorAll('button, a.member-tab, a.top-nav-pill, a.auth-dock-tab')
    );
    const smallTargets: { tag: string; text: string; width: number; height: number }[] = [];
    for (const el of els) {
      const rect = el.getBoundingClientRect();
      if (rect.width === 0 || rect.height === 0) continue;
      if (rect.height < 44) {
        smallTargets.push({
          tag: el.tagName,
          text: (el.textContent || '').trim().slice(0, 35),
          width: Math.round(rect.width),
          height: Math.round(rect.height),
        });
      }
    }
    return {
      totalInteractiveChecked: els.filter((e) => e.getBoundingClientRect().height > 0).length,
      under44pxCount: smallTargets.length,
      examples: smallTargets.slice(0, 10),
    };
  });

  // Kiểm tra prefers-reduced-motion trong CSS
  const hasReducedMotionCss = await page.evaluate(() => {
    for (const sheet of Array.from(document.styleSheets)) {
      try {
        for (const rule of Array.from(sheet.cssRules || [])) {
          if (rule instanceof CSSMediaRule && rule.conditionText?.includes('prefers-reduced-motion')) {
            return true;
          }
        }
      } catch {
        // Ignore cross-origin sheets if any
      }
    }
    return false;
  });

  return {
    routeName,
    seriousOrCriticalCount: seriousOrCritical.length,
    totalViolationsCount: axeRes.violations.length,
    allViolations,
    touchAudit,
    hasReducedMotionCss,
  };
}

test.describe('Nhóm I - Kiểm thử E2E Trọn Vòng, Trạng Thái UI & Khả Năng Truy Cập', () => {
  const ts = Date.now().toString().slice(-6);
  const a11ySummary: any[] = [];

  test('1. Full Daily E2E + Empty/Error States + Live Connect 2-Browser + P2P Chat + A11y', async ({
    browser,
  }) => {
    const ctxA: BrowserContext = await browser.newContext();
    const ctxB: BrowserContext = await browser.newContext();
    const pageA: Page = await ctxA.newPage();
    const pageB: Page = await ctxB.newPage();

    try {
      // --- A. Kiểm tra Axe trên trang /login trước khi đăng nhập ---
      await pageA.goto('/login');
      a11ySummary.push(await runAxeAndTouchTargetAudit(pageA, '/login'));

      // Kiểm tra bàn phím Tab trên /login
      await pageA.focus('#login-username');
      await pageA.keyboard.press('Tab');
      const focusedAfterTab = await pageA.evaluate(() => document.activeElement?.id || '');
      expect(focusedAfterTab).toBe('login-password');

      // --- B0. Kiểm tra trạng thái rỗng ở /today bằng tài khoản tuổi 48 (lệch tuổi 4 demo DataSeeder) ---
      const ctxEmpty = await browser.newContext();
      try {
        const pageEmpty = await ctxEmpty.newPage();
        await registerUserViaUi(pageEmpty, {
          username: `qa_empty_${ts}`,
          email: `qa_empty_${ts}@qa.local`,
          displayName: `Cô Đơn ${ts}`,
          age: 48,
          gender: 'MALE',
          interestedIn: 'FEMALE',
          interests: 'coding,coffee',
          bio: 'Kiểm thử trạng thái không có gợi ý phù hợp theo độ tuổi.',
          password: 'password123',
        });
        await pageEmpty.waitForSelector('.daily-hero-banner');
        await expect(pageEmpty.locator('.empty-state-card')).toBeVisible({ timeout: 10_000 });
      } finally {
        await ctxEmpty.close();
      }

      // --- B. Đăng ký User A & User B hợp lệ lẫn nhau -> đợi UDP heartbeat Peer Agent ---
      await registerUserViaUi(pageA, {
        username: `qa_e2e_a_${ts}`,
        email: `qa_a_${ts}@qa.local`,
        displayName: `Anh Khoa ${ts}`,
        age: 24,
        gender: 'MALE',
        interestedIn: 'FEMALE',
        interests: 'coding,coffee,music',
        bio: 'Xin chào mình là kỹ sư thích cà phê và lập trình.',
        password: 'password123',
      });

      await registerUserViaUi(pageB, {
        username: `qa_e2e_b_${ts}`,
        email: `qa_b_${ts}@qa.local`,
        displayName: `Minh Châu ${ts}`,
        age: 22,
        gender: 'FEMALE',
        interestedIn: 'MALE',
        interests: 'coding,coffee,music',
        bio: 'Mình thích âm nhạc, cà phê và lập trình sáng tạo.',
        password: 'password123',
      });

      // Đợi UDP heartbeat từ Peer Agent A/B cập nhật trạng thái online trên QA Server
      await pageA.waitForTimeout(3000);

      // --- C. Kiểm tra /profile & cập nhật tiêu chí ---
      await pageA.goto('/profile');
      await pageA.waitForSelector('#prof-displayName');
      a11ySummary.push(await runAxeAndTouchTargetAudit(pageA, '/profile'));

      await pageA.fill('#pref-minAge', '20');
      await pageA.fill('#pref-maxAge', '28');
      await pageA.click('button:has-text("Lưu Toàn Bộ Hồ Sơ")');
      await expect(pageA.locator('.status-banner')).toContainText('Đã lưu hồ sơ');

      // --- D. Mở /today trên A: <= 5 thẻ, lý do, tiến độ, đếm ngược ---
      await pageA.goto('/today');
      await pageA.waitForSelector('.daily-hero-banner');
      await pageA.waitForSelector('.daily-pick-card', { timeout: 15_000 });
      const todayAudit = await runAxeAndTouchTargetAudit(pageA, '/today');

      const cardCountA = await pageA.locator('.daily-pick-card').count();
      expect(cardCountA).toBeGreaterThanOrEqual(1);
      expect(cardCountA).toBeLessThanOrEqual(5);
      await expect(pageA.locator('.daily-countdown-clock')).toContainText(':');
      await expect(pageA.locator('.explainable-reasons-box').first()).toBeVisible();

      // Kiểm tra trạng thái Mất mạng / Lỗi ở /today ngay trên pageA (giữ sessionStorage)
      await pageA.route('**/api/recommendations/today', (route) => route.abort());
      await pageA.reload();
      await expect(pageA.locator('.empty-state-title')).toContainText('Không thể tải danh sách', {
        timeout: 15_000,
      });
      await pageA.unroute('**/api/recommendations/today');
      await pageA.reload();
      await pageA.waitForSelector('.daily-pick-card', { timeout: 15_000 });

      // Kiểm tra modal chi tiết và hành vi đóng bằng phím Escape (a11y keyboard)
      await pageA.locator('.daily-pick-card >> button:has-text("Xem Hồ Sơ")').first().click();
      await expect(pageA.locator('[role="dialog"]')).toBeVisible();
      await pageA.keyboard.press('Escape');
      const modalClosedByEscape = await pageA.locator('[role="dialog"]').isHidden();
      (todayAudit as any).modalClosedByEscape = modalClosedByEscape;
      a11ySummary.push(todayAudit);
      if (!modalClosedByEscape) {
        await pageA.click('[aria-label="Đóng chi tiết hồ sơ"]');
        await expect(pageA.locator('[role="dialog"]')).toBeHidden();
      }

      // --- E. E2E Live Connect giữa 2 trình duyệt độc lập (/connect) ---
      // Dùng 2 tài khoản mới đăng ký chưa match nhau (không bấm Thích ở /today)
      await pageA.goto('/connect');
      await pageB.goto('/connect');
      await pageA.waitForSelector('.daily-hero-banner');
      await pageB.waitForSelector('.daily-hero-banner');
      await pageA.waitForTimeout(2000);
      a11ySummary.push(await runAxeAndTouchTargetAudit(pageA, '/connect'));

      // Kiểm tra số người online thật (phải >= 1, không hiện ảo hàng trăm người)
      const onlineText = await pageA.locator('.daily-stat-value').first().innerText();
      expect(onlineText).toMatch(/\d+ người online/);

      // Vào hàng đợi và thử nút Hủy Tìm Kiếm
      await pageA.click('button:has-text("Bắt Đầu Kết Nối Ngay")');
      await expect(pageA.locator('button:has-text("Hủy Tìm Kiếm")')).toBeVisible();
      await pageA.click('button:has-text("Hủy Tìm Kiếm")');
      await expect(pageA.locator('button:has-text("Bắt Đầu Kết Nối Ngay")')).toBeVisible();

      // Cả hai vào hàng đợi cùng lúc -> nhận đề xuất PROPOSED
      await pageA.click('button:has-text("Bắt Đầu Kết Nối Ngay")');
      await pageB.click('button:has-text("Bắt Đầu Kết Nối Ngay")');

      await expect(pageA.locator('.proposal-card')).toBeVisible({ timeout: 15_000 });
      await expect(pageB.locator('.proposal-card')).toBeVisible({ timeout: 15_000 });
      await expect(pageA.locator('.proposal-timer-pill')).toContainText('giây để xác nhận');

      // Cả hai bấm Chấp Nhận Kết Nối -> CONNECTED -> Tiếp Tục Kết Bạn -> Match chính thức
      await pageA.click('button:has-text("Chấp Nhận Kết Nối")');
      await pageB.click('button:has-text("Chấp Nhận Kết Nối")');

      await expect(pageA.locator('.chat-messages')).toBeVisible({ timeout: 10_000 });
      await expect(pageB.locator('.chat-messages')).toBeVisible({ timeout: 10_000 });

      await pageA.click('button:has-text("Tiếp Tục Kết Bạn")');
      await pageB.click('button:has-text("Tiếp Tục Kết Bạn")');

      await expect(pageA.locator('button:has-text("Mở Hội Thoại Ở Mục Tin Nhắn")')).toBeVisible({
        timeout: 10_000,
      });

      // Đóng MatchModal ("Kết Nối Thành Công!") nếu bật đè lên nút bên dưới
      const dismissModalA = pageA.locator('.modal-backdrop button:has-text("Tiếp Tục Khám Phá")');
      if (await dismissModalA.isVisible({ timeout: 3000 }).catch(() => false)) {
        await dismissModalA.click();
      }
      const dismissModalB = pageB.locator('.modal-backdrop button:has-text("Tiếp Tục Khám Phá")');
      if (await dismissModalB.isVisible({ timeout: 3000 }).catch(() => false)) {
        await dismissModalB.click();
      }

      // Mở mục /messages để kiểm tra hội thoại đã được lưu & audit a11y
      await pageA.click('button:has-text("Mở Hội Thoại Ở Mục Tin Nhắn")');
      await pageA.waitForURL('**/messages**');
      await expect(pageA.locator('.match-item')).toHaveCount(1);
      await pageA.locator('.match-item').first().click();
      a11ySummary.push(await runAxeAndTouchTargetAudit(pageA, '/messages'));

      // Gửi tin nhắn P2P từ A -> B trong mục Tin Nhắn (placeholder thực tế: "Nhắn tin cho <name>...")
      await pageB.goto('/messages');
      await expect(pageB.locator('.match-item')).toHaveCount(1);
      await pageB.locator('.match-item').first().click();
      await pageA.waitForTimeout(1500);

      const chatInputA = pageA.locator('input[placeholder*="Nhắn tin cho"]');
      await expect(chatInputA).toBeVisible({ timeout: 10_000 });
      await chatInputA.fill(`Xin chao E2E ${ts}`);
      await pageA.click('button:has-text("Gửi")');
      await expect(pageB.locator('.msg-bubble.partner')).toContainText(`Xin chao E2E ${ts}`, {
        timeout: 10_000,
      });

      // Quay lại /today trên pageA để xác nhận nút Thích hoạt động trên thẻ gợi ý
      await pageA.goto('/today');
      await pageA.waitForSelector('.daily-pick-card button.btn-like', { timeout: 10_000 });
      await pageA.locator('.daily-pick-card button.btn-like').first().click();
      await expect(pageA.locator('.daily-acted-pill.liked').first()).toBeVisible({ timeout: 10_000 });
    } finally {
      fs.mkdirSync(RESULTS_DIR, { recursive: true });
      fs.writeFileSync(
        path.join(RESULTS_DIR, 'group_i_axe_and_touch_audit.json'),
        JSON.stringify(a11ySummary, null, 2),
        'utf-8'
      );
      await ctxA.close();
      await ctxB.close();
    }
  });

  test('2. Strict WCAG 2.1 AA Gate (Axe 0 Serious/Critical, Touch >= 44px, Escape Modal)', async () => {
    const auditPath = path.join(RESULTS_DIR, 'group_i_axe_and_touch_audit.json');
    expect(fs.existsSync(auditPath)).toBe(true);
    const items = JSON.parse(fs.readFileSync(auditPath, 'utf-8')) as any[];
    expect(items.length).toBeGreaterThanOrEqual(5);

    const issues: string[] = [];
    for (const item of items) {
      if (item.seriousOrCriticalCount > 0) {
        issues.push(`${item.routeName}: ${item.seriousOrCriticalCount} serious/critical axe violation(s)`);
      }
      if (item.totalViolationsCount > 0) {
        issues.push(`${item.routeName}: ${item.totalViolationsCount} total axe violation(s)`);
      }
      if (item.touchAudit?.under44pxCount > 0) {
        issues.push(`${item.routeName}: ${item.touchAudit.under44pxCount} touch target(s) < 44px`);
      }
      if (item.modalClosedByEscape === false) {
        issues.push(`${item.routeName}: detail modal does not close on Escape`);
      }
    }
    expect(issues, `Phát hiện lỗi WCAG/UI thực tế: ${issues.join(' | ')}`).toEqual([]);
  });
});
