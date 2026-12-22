"""Real Vue production bundle -> proxy -> backend -> disposable MySQL. Actual role logins, registration, lab, dispensing, transfer, admission and audit."""

import os, re, shutil, subprocess, time, urllib.request
from pathlib import Path
from playwright.sync_api import sync_playwright, expect
from dbfixture import sql

assert os.environ.get("CLINIC_DISPOSABLE") == "1"
root = Path(__file__).resolve().parents[1]
port = os.environ.get("CLINIC_TEST_UI_PORT", "15327")
site = "http://127.0.0.1:" + port
vite = subprocess.Popen(
    [
        os.environ.get("NODE") or shutil.which("node"),
        "node_modules/vite/bin/vite.js",
        "preview",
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
pw = os.environ["CLINIC_DEMO_PASSWORD"]
try:
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    for _ in range(75):
        try:
            opener.open(site + "/api/v1/departments", timeout=1).close()
            break
        except OSError:
            time.sleep(0.2)
    else:
        raise RuntimeError("Production UI preview not available")
    with sync_playwright() as p:
        b = p.chromium.launch(
            executable_path=os.getenv("QA_CHROMIUM") or shutil.which("chromium"),
            args=["--no-sandbox", "--disable-dev-shm-usage"],
        )
        page = b.new_page(
            viewport={"width": 390, "height": 844},
            locale="zh-CN",
            timezone_id="Asia/Shanghai",
        )
        page.set_default_timeout(10000)
        errs = []
        page.on("pageerror", lambda e: errs.append(str(e)))
        page.goto(site)

        def evidence(label, box):
            # 留下实际页面文本，不保存账号口令/会话令牌。可选截图只取虚构业务卡片。
            import json

            print(
                "UI-EVIDENCE",
                label,
                json.dumps(box.inner_text(), ensure_ascii=False),
                flush=True,
            )
            if os.getenv("CLINIC_FULL_CAPTURES"):
                directory = Path(os.environ["CLINIC_FULL_CAPTURES"])
                directory.mkdir(parents=True, exist_ok=True)
                box.screenshot(path=str(directory / (label + ".png")))

        def button(name):
            return page.get_by_role("button", name=name, exact=True)

        def switch(name, label=None):
            if button("退出").count():
                button("退出").click()
                expect(button("登录演示账号")).to_be_visible()
            if label:
                summary = page.get_by_text("院内岗位演示入口", exact=True)
                if not button(label + " · " + name).is_visible():
                    summary.click()
                button(label + " · " + name).click()
                expect(page.get_by_label("账号", exact=True)).to_have_value(name)
            else:
                button("登录演示账号").click()
                page.get_by_label("账号", exact=True).fill(name)
            page.get_by_label("口令", exact=True).fill(pw)
            button("登录").click()
            expect(button("退出")).to_be_visible()
            expect(page.get_by_role("status").first).to_contain_text("已登录")

        def status(cont):
            expect(page.locator(".outpatient > [role=status]")).to_contain_text(cont)

        def open_visit(vid):
            page.get_by_label("按编号查询").fill(vid)
            button("查询工作队列").click()
            expect(page.locator("article").filter(has_text=vid)).to_have_count(1)
            button("打开就诊").click()
            expect(page.get_by_test_id("visit-id")).to_have_text(vid)

        def order(kind, title):
            page.get_by_label("单据类型").select_option(kind)
            page.get_by_label("虚构项目名称").fill(title)
            if kind == "RX":
                page.get_by_label("签发药品名称").fill("虚构药品甲")
                page.get_by_label("签发规格").fill("教学包装S")
                page.get_by_label("签发数量").fill("2")
            button("签发单据").click()
            expect(
                page.locator(".op-detail article").filter(has_text=title)
            ).to_have_count(1)

        def executor(name, desk, title, result, action):
            switch(name, desk)
            tile = page.locator("article").filter(has_text=title)
            expect(tile).to_have_count(1)
            tile.get_by_role("button", name="查看单据").click()
            page.get_by_label("复核就诊人编号").fill("p21")
            if name == "lab":
                for label, v, unit in [
                    ("模拟指标甲", "1.25", "U-A"),
                    ("模拟指标乙", "2", "U-B"),
                ]:
                    page.get_by_label(label + "数值").fill(v)
                    page.get_by_label(label + "单位").fill(unit)
            if name == "pharmacy":
                page.get_by_label("核验药品名称").fill("虚构药品甲")
                page.get_by_label("核验规格").fill("教学包装S")
                page.get_by_label("核验数量").fill("9")
            page.get_by_label("虚构执行结果").fill(result)
            if name == "pharmacy":
                button(action).click()
                status("不符")
                page.get_by_label("核验数量").fill("2")
            button(action).click()
            status("回写原就诊")
            page.reload()
            page.locator("article").filter(has_text=title).get_by_role(
                "button", name="查看单据"
            ).click()
            expect(page.locator(".op-detail")).to_contain_text(result)
            evidence("executed-" + name, page.locator(".op-detail"))
            assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")

        switch("demo21")
        page.locator(".card").filter(has_text="林医生").first.get_by_role(
            "button", name="选择时段"
        ).click()
        button("确认预约").click()
        expect(page.get_by_text("到院核对：", exact=False)).to_be_visible()
        aid = page.locator(".op-code").inner_text()
        assert aid.startswith("a-")
        print(
            "PASS UI patient booked through existing entry; report card contains appointment and patient IDs.",
            flush=True,
        )
        switch("cashier", "挂号收费")
        page.get_by_label("预约编号", exact=True).fill(aid)
        page.get_by_label("就诊人编号", exact=True).fill("p21")
        button("核对预约信息").click()
        expect(page.get_by_test_id("registration-preview")).to_contain_text("东院区")
        expect(page.get_by_test_id("registration-preview")).to_contain_text("¥15.00")
        expect(page.get_by_test_id("registration-preview")).to_contain_text("09:00")
        button("核对并登记").click()
        status("登记已核实")
        vid = page.get_by_test_id("visit-id").inner_text()
        assert vid.startswith("v-")
        button("确认模拟挂号收费").click()
        status("不发生真实交易")
        evidence("cashier-15", page.locator(".op-detail"))
        assert sql("select count(*) from op_charge where visit_id='" + vid + "'") == "1"
        switch("doctor", "林医生接诊")
        open_visit(vid)
        page.get_by_label("虚构门诊记录").fill("虚构门诊记录·仅用于流程测试")
        button("保存接诊记录").click()
        status("门诊记录已保存")
        expect(page.locator(".transfer")).to_be_visible()
        expect(page.get_by_role("button", name="提交转住院申请")).to_be_visible()
        page.get_by_label("拟入科室", exact=True).select_option("general")
        page.get_by_label("虚构转住院原因").fill("纯虚构课堂场景")
        button("提交转住院申请").click()
        ref = page.get_by_test_id("transfer-id").inner_text()
        assert ref.startswith("tr-")
        expect(page.locator(".transfer-row")).to_contain_text("待登记")
        order("EXAM", "演练检查甲")
        order("LAB", "演练检验乙")
        button("结束本次就诊").click()
        status("仍有未执行")
        executor("exam", "检查", "演练检查甲", "检查模拟回报甲", "提交回传结果")
        executor("lab", "检验", "演练检验乙", "检验模拟回报乙", "提交回传结果")
        switch("doctor", "林医生接诊")
        open_visit(vid)
        expect(page.locator(".op-detail")).to_contain_text("检查模拟回报甲")
        expect(page.locator(".op-detail")).to_contain_text("检验模拟回报乙")
        for t in ("演练检查甲", "演练检验乙"):
            tile = page.locator(".op-detail article").filter(has_text=t)
            tile.get_by_role("button", name="标记结果已阅").click()
            expect(tile).to_contain_text("已阅结果")
        order("PROCEDURE", "模拟处置丙")
        order("RX", "模拟处方丁")
        executor("procedure", "处置岗（门诊治疗）", "模拟处置丙", "虚构处置登记", "登记处置执行")
        executor("pharmacy", "药房", "模拟处方丁", "虚构发药登记", "登记模拟发药")
        switch("doctor", "林医生接诊")
        open_visit(vid)
        button("结束本次就诊").click()
        status("已结束")
        page.reload()
        open_visit(vid)
        expect(page.locator(".op-detail article")).to_have_count(4)
        for x in ("虚构处置登记", "虚构发药登记", "检查模拟回报甲", "检验模拟回报乙"):
            expect(page.locator(".op-detail")).to_contain_text(x)
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
        if os.getenv("CLINIC_OP_CAPTURE"):
            page.screenshot(path=os.environ["CLINIC_OP_CAPTURE"], full_page=True)
        assert (
            sql(
                "select count(*) from op_order o join op_fulfillment f on f.order_id=o.id where o.visit_id='"
                + vid
                + "'"
            )
            == "4"
        )
        switch("admission", "东院区入院登记")
        page.get_by_label("就诊号或申请号").fill(ref)
        button("查询入院申请").click()
        button("核对本申请").click()
        page.get_by_label("核对就诊人编号").fill("p18")
        page.get_by_label("核对拟入科室").select_option("general")
        button("确认入院登记").click()
        expect(page.locator(".transfer [role=status]")).to_contain_text("不符")
        page.get_by_label("核对就诊人编号").fill("p21")
        button("确认入院登记").click()
        inpatient = page.get_by_test_id("admission-id").inner_text()
        page.reload()
        page.get_by_label("就诊号或申请号").fill(vid)
        button("查询入院申请").click()
        expect(page.get_by_test_id("admission-id")).to_have_text(inpatient)
        switch("doctor", "林医生接诊")
        open_visit(vid)
        expect(page.get_by_test_id("admission-id")).to_have_text(inpatient)
        expect(page.locator(".op-detail")).to_contain_text("U-A")
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
        evidence("doctor-and-admission", page.locator(".op-detail"))
        if os.getenv("CLINIC_FULL_CAPTURE"):
            page.screenshot(path=os.environ["CLINIC_FULL_CAPTURE"], full_page=True)
        # 第二笔仍走相同客户端。先在脚本拥有的隔离库配置同日另一个时段为10元。
        sql("update slot set fee=1000 where id='s2'")
        switch("demo21")
        page.locator(".card").filter(has_text="林医生").filter(
            has_text="14:00"
        ).get_by_role("button", name="选择时段").click()
        button("确认预约").click()
        expect(page.get_by_text("到院核对：", exact=False)).to_be_visible()
        second_aid = page.locator(".op-code").inner_text()
        assert second_aid != aid
        switch("cashier", "挂号收费")
        page.get_by_label("预约编号", exact=True).fill(second_aid)
        page.get_by_label("就诊人编号", exact=True).fill("p21")
        button("核对预约信息").click()
        expect(page.get_by_test_id("registration-preview")).to_contain_text("¥10.00")
        button("核对并登记").click()
        status("登记已核实")
        second_vid = page.get_by_test_id("visit-id").inner_text()
        assert second_vid != vid
        button("确认模拟挂号收费").click()
        status("不发生真实交易")
        evidence("cashier-10", page.locator(".op-detail"))
        switch("doctor", "林医生接诊")
        open_visit(second_vid)
        page.get_by_label("虚构门诊记录").fill("本次无需开单的虚构记录。")
        button("保存接诊记录").click()
        status("门诊记录已保存")
        button("结束本次就诊").click()
        status("已结束")
        evidence("doctor-no-orders", page.locator(".op-detail"))
        switch("cashier", "挂号收费")
        page.get_by_text("挂号费核对与岗位审计", exact=True).click()
        button("查询当日核对数").click()
        expect(page.get_by_test_id("daily")).to_contain_text("已执行单据 4 张")
        expect(page.get_by_test_id("daily")).to_contain_text("¥25.00")
        expect(page.get_by_test_id("daily")).to_contain_text("就诊 2 次；收费 2 笔")
        evidence("daily-25", page.get_by_test_id("daily"))
        db_rows = sql(
            "select v.appointment_id,v.id,c.id,c.amount_cents,(select count(*) from op_order o join op_fulfillment f on f.order_id=o.id where o.visit_id=v.id) from op_visit v join op_charge c on c.visit_id=v.id order by c.amount_cents desc"
        )
        assert [r.split()[-2:] for r in db_rows.splitlines()] == [
            ["1500", "4"],
            ["1000", "0"],
        ]
        assert (
            aid in db_rows
            and second_aid in db_rows
            and vid in db_rows
            and second_vid in db_rows
        )
        print(
            "SQL-EVIDENCE ordered receipt rows (appointment,visit,receipt,cents,executed):",
            db_rows.replace("\n", " | "),
            flush=True,
        )
        page.get_by_label("统计院区").select_option("west")
        button("查询当日核对数").click()
        expect(page.get_by_text("当日暂无登记记录。")).to_be_visible()
        page.route("**/outpatient/reconciliation?*", lambda route: route.abort())
        button("查询当日核对数").click()
        expect(page.get_by_text("请重试查询。", exact=False)).to_be_visible()
        expect(page.get_by_test_id("daily")).to_have_count(0)
        expect(page.get_by_text("当日暂无登记记录。")).to_have_count(0)
        page.unroute("**/outpatient/reconciliation?*")
        page.get_by_label("统计院区").select_option("east")
        button("查询当日核对数").click()
        expect(page.get_by_test_id("daily")).to_contain_text("已执行单据 4 张")
        switch("demo21")
        button("我的预约").click()
        page.locator(".row").filter(has_text=aid).get_by_role(
            "button", name="查看报到卡"
        ).click()
        expect(page.get_by_text("已到院登记，不再开放线上退号或改约。")).to_be_visible()
        assert not button("退号").count() and not button("暂锁新号").count()
        print(
            "PASS UI A19–A28 main flow: eight role logins, fee preview/receipt, result return and review, optional execution/dispensing, trace after reload; no patient retreat controls, no 390px overflow, no uncaught JS.",
            flush=True,
        )
        assert not errs, errs
        b.close()
finally:
    vite.terminate()
    vite.wait(timeout=10)
