"""Real Chromium UI walk-through. Required extras: Python Playwright, Chromium, frontend npm ci."""

import os, re, subprocess, time, shutil, urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright, expect
from smoke import call, login, today, key

root = Path(__file__).resolve().parents[1]
port = os.environ.get("CLINIC_TEST_UI_PORT", "15197")
site = "http://127.0.0.1:" + port
p = subprocess.Popen(
    [
        os.getenv("NODE") or shutil.which("node"),
        "node_modules/vite/bin/vite.js",
        "--host",
        "127.0.0.1",
        "--port",
        port,
        "--strictPort",
    ],
    cwd=root / "frontend",
    env={**os.environ, "CLINIC_API": os.environ["CLINIC_BASE"]},
    stdout=subprocess.DEVNULL,
    stderr=subprocess.STDOUT,
)
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
pw = os.environ["CLINIC_DEMO_PASSWORD"]


def loginUI(page, name):
    page.get_by_role("button", name="登录演示账号").click()
    page.get_by_label("账号", exact=True).fill(name)
    page.get_by_label("口令", exact=True).fill(pw)
    page.get_by_role("button", name="登录", exact=True).click()
    expect(page.get_by_role("status").first).to_contain_text("已登录")


try:
    for _ in range(60):
        try:
            opener.open(site, timeout=1).close()
            break
        except OSError:
            time.sleep(0.2)
    else:
        raise RuntimeError("Vite failed to start")
    with sync_playwright() as play:
        chrome = (
            os.getenv("QA_CHROMIUM")
            or shutil.which("chromium")
            or shutil.which("google-chrome")
        )
        browser = play.chromium.launch(
            executable_path=chrome, args=["--no-sandbox", "--disable-dev-shm-usage"]
        )
        page = browser.new_page(viewport={"width": 390, "height": 844}, locale="zh-CN")
        page.set_default_timeout(7500)
        errs = []
        page.on("pageerror", lambda e: errs.append(str(e)))
        page.goto(site)
        expect(page.get_by_role("heading", name="筛选号源")).to_be_visible()
        expect(page.locator(".card").first).to_be_visible()
        page.get_by_text("用演示标签辅助选科", exact=True).click()
        page.get_by_label("标签或诉求").fill("复诊")
        page.get_by_role("button", name="查看匹配理由").click()
        expect(page.get_by_text("使用这个科室")).to_be_visible()
        page.get_by_text("同科医生并列比较", exact=True).click()
        boxes = (
            page.locator("details")
            .filter(has_text="同科医生并列比较")
            .get_by_role("checkbox")
        )
        boxes.nth(0).check()
        boxes.nth(1).check()
        page.get_by_role("button", name="比较所选医生").click()
        expect(page.get_by_text("最早可约：", exact=False).first).to_be_visible()
        loginUI(page, "demo21")
        page.locator(".card").filter(has_text="剩余").first.get_by_role(
            "button", name="选择时段"
        ).click()
        expect(page.get_by_text("预约前核对")).to_be_visible()
        # Forward the original POST exactly once, then drop only its RESPONSE.
        watched = []

        def lost(route):
            if route.request.method == "POST":
                observed = route.fetch()
                assert observed.status == 201
                watched.append(route.request.headers.get("idempotency-key"))
                route.abort("failed")
            else:
                route.continue_()

        page.route("**/api/v1/appointments", lost)
        page.get_by_role("button", name="确认预约").click()
        expect(page.get_by_text("连接中断，结果仍未知。")).to_be_visible()
        expect(page.get_by_text("上一笔操作的结果需要核实")).to_be_visible()
        assert len(watched) == 1
        page.unroute("**/api/v1/appointments", lost)
        page.reload()
        page.get_by_role("button", name="核实原操作").click()
        expect(page.get_by_role("heading", name="报到卡 · 有效")).to_be_visible()
        expect(page.get_by_role("status").first).to_contain_text("操作已核实成功")
        print(
            "PASS UI A01/A07: guided triage, doctor comparison, drop committed HTTP response, reload and recover same booking via original key",
            flush=True,
        )
        page.get_by_role("button", name="暂锁新号").click()
        expect(page.get_by_text("暂锁剩余", exact=False)).to_be_visible()
        page.reload()
        expect(page.get_by_text("暂锁剩余", exact=False)).to_be_visible()
        page.route(
            "**/api/v1/holds/*/confirm",
            lambda route: (route.fetch(), route.abort("failed")),
        )
        page.get_by_role("button", name="确认改约").click()
        expect(page.get_by_text("连接中断，结果仍未知。")).to_be_visible()
        page.reload()
        page.get_by_role("button", name="核实原操作").click()
        expect(page.get_by_role("status").first).to_contain_text("操作已核实成功")
        expect(page.get_by_role("heading", name="报到卡 · 有效")).to_be_visible()
        expect(page.get_by_text("已改约", exact=True).first).to_be_visible()
        page.get_by_role("button", name="退号", exact=True).click()
        page.get_by_role("button", name="确认退号").click()
        expect(page.get_by_role("heading", name="报到卡 · 已取消")).to_be_visible()
        print(
            "PASS UI A05/A08/A09/A16: open original appointment, lock, find hold after reload, confirm swap, cancel verified new booking",
            flush=True,
        )
        page.get_by_role("button", name="查号预约", exact=True).click()
        page.locator(".card").filter(has_text="已满").first.get_by_role(
            "button", name="备选与候补"
        ).click()
        page.get_by_role("button", name="查看备选").click()
        page.get_by_role("button", name="候补这个时段").click()
        expect(page.get_by_text("候补已登记：", exact=False)).to_be_visible()
        page.get_by_role("button", name="个人工作台").click()
        page.get_by_text("我的候补订阅", exact=True).click()
        expect(page.get_by_text("等待中", exact=False).first).to_be_visible()
        page.get_by_text("代办授权与常用就诊人", exact=True).click()
        page.get_by_label("实际就诊人编号").fill("p18")
        page.get_by_role("button", name="提交代办申请").click()
        expect(page.get_by_text("已提交；在对方确认前", exact=False)).to_be_visible()
        page.get_by_role("button", name="退出", exact=True).click()
        expect(page.get_by_role("button", name="登录演示账号")).to_be_visible()
        assert page.evaluate(
            "['auth','patient','pending','draft'].every(k=>sessionStorage.getItem('cloud-clinic-v1:'+k)===null)"
        )
        loginUI(page, "demo18")
        page.get_by_role("button", name="个人工作台").click()
        page.get_by_text("代办授权与常用就诊人", exact=True).click()
        page.get_by_role("button", name="核对申请").first.click()
        page.get_by_role("button", name="确认授权").click()
        expect(page.get_by_text("授权已生效。")).to_be_visible()
        page.get_by_role("button", name="退出", exact=True).click()
        loginUI(page, "demo21")
        page.get_by_role("button", name="个人工作台").click()
        page.get_by_text("代办授权与常用就诊人", exact=True).click()
        page.get_by_role("button", name="保存常用就诊人").first.click()
        expect(page.get_by_text("已加入常用就诊人", exact=False)).to_be_visible()
        page.get_by_role("button", name="查号预约", exact=True).click()
        page.locator(".card").filter(has_text="剩余").first.get_by_role(
            "button", name="选择时段"
        ).click()
        expect(page.get_by_text("预约前核对")).to_be_visible()
        # Hold one legitimate read so a fast backend cannot hide the former busy/logout race.
        bookings_read = re.compile(r"/api/v1/appointments\?patientId=p18(?:&|$)")
        held = []
        page.route(bookings_read, lambda route: held.append(route))
        with page.expect_request(lambda r: bool(bookings_read.search(r.url))):
            page.locator(".who select").select_option("p18")
        expect(page.get_by_text("预约前核对")).not_to_be_visible()
        logout_button = page.get_by_role("button", name="退出", exact=True)
        expect(logout_button).to_be_disabled()
        for _ in range(100):
            if held:
                break
            page.wait_for_timeout(10)
        assert len(held) == 1
        with page.expect_response(lambda r: bool(bookings_read.search(r.url))):
            held[0].continue_()
        page.unroute(bookings_read)
        expect(logout_button).to_be_enabled()
        assert page.evaluate("sessionStorage.getItem('cloud-clinic-v1:draft')===null")
        print(
            "PASS UI A03/A14/NF04: standby, proxy application → owner consent, logout clears session, switching patient discards old draft",
            flush=True,
        )
        logout_button.click()
        expect(page.get_by_role("button", name="登录演示账号")).to_be_visible()
        print(
            "PASS UI busy/logout: patient-switch read in flight disables logout; after refresh one click clears session.",
            flush=True,
        )
        loginUI(page, "staff")
        expect(page.get_by_role("heading", name="门诊配置台")).to_be_visible()
        page.get_by_label("默认指引").fill("演示预览｜提前十分钟｜咨询大厅")
        page.get_by_role("button", name="预览科室变更").click()
        expect(page.get_by_role("button", name="确认保存变更")).to_be_visible()
        page.get_by_role("button", name="确认保存变更").click()
        expect(page.get_by_text("变更已保存并记录操作人。")).to_be_visible()
        assert page.evaluate("document.documentElement.scrollWidth") <= 390
        assert not errs, errs
        print(
            "PASS UI F13: staff preview and confirm write; 390px viewport, no horizontal overflow or uncaught JS errors.",
            flush=True,
        )
        browser.close()
finally:
    p.terminate()
    try:
        p.wait(timeout=5)
    except subprocess.TimeoutExpired:
        p.kill()
