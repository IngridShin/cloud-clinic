package clinic.outpatient;

import static clinic.common.Data.*;

import clinic.common.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;

/** 检验值和签发/发药明细以独立子表保存，不把数字、单位和规格拼成难以校验的文本。 */
@Service
public class OrderDetails {
  final Data d;

  OrderDetails(Data d) {
    this.d = d;
  }

  record Item(String drug, String spec, int quantity) {}

  Item item(Map<String, Object> b) {
    return new Item(req(b, "drug", 80), req(b, "spec", 60), integer(b, "quantity", 1, 999));
  }

  Item signed(String oid) {
    return item(d.one("select drug,spec,quantity from rx_item where order_id=?", oid));
  }

  void sign(String oid, Item item) {
    d.db.update(
        "insert into rx_item values(?,?,?,?)", oid, item.drug(), item.spec(), item.quantity());
  }

  /** 将通用单据扩展为岗位可见的明细：处方读取签发和核验两份信息，检验读取面板及已回填数值。 */
  Map<String, Object> decorate(Map<String, Object> row) {
    String id = st(row, "orderId");
    if ("RX".equals(row.get("kind"))) {
      row.put("signedItem", d.one("select drug,spec,quantity from rx_item where order_id=?", id));
      if (row.get("doneAt") != null)
        row.put(
            "dispensedItem",
            d.one(
                "select drug,spec,quantity,verified_patient_id as patientId from rx_dispensing"
                    + " where order_id=?",
                id));
    }
    if ("LAB".equals(row.get("kind")))
      row.put(
          "metrics",
          d.db.queryForList(
              "select m.code,m.label,m.unit,v.numeric_value as value from lab_metric m left join"
                  + " lab_value v on v.metric_code=m.code and v.order_id=? order by m.code",
              id));
    return row;
  }

  /** 所有必填指标必须恰好出现一次；拒绝无单位、错单位、非数值和超出 DECIMAL(12,4) 精度的输入。 */
  Map<String, BigDecimal> values(Map<String, Object> b) {
    var expected = d.db.queryForList("select code,unit from lab_metric order by code");
    if (!(b.get("metrics") instanceof List<?> input)) throw Problem.bad("检验指标列表");
    if (input.size() > expected.size()) throw Problem.bad("检验指标编号或重复项");
    if (expected.isEmpty()) throw Problem.bad("检验面板未配置");
    var out = new TreeMap<String, BigDecimal>();
    var units = new HashMap<String, String>();
    for (var row : expected) units.put(st(row, "code"), st(row, "unit"));
    for (var raw : input) {
      if (!(raw instanceof Map<?, ?> v)
          || !(v.get("code") instanceof String code)
          || !units.containsKey(code)
          || out.containsKey(code)) throw Problem.bad("检验指标编号或重复项");
      if (!units.get(code).equals(v.get("unit"))) throw Problem.bad(code + " 单位");
      String s = Objects.toString(v.get("value"), "").strip();
      if (!s.matches("-?[0-9]{1,8}(?:[.][0-9]{1,4})?"))
        throw Problem.bad(code + " 数值（最多8位整数、4位小数）");
      out.put(code, new BigDecimal(s).setScale(4));
    }
    // 某一项完全没传时，也明确告诉检验岗缺的是哪一项，而不是笼统提示“表单有错”。
    for (var code : units.keySet()) if (!out.containsKey(code)) throw Problem.bad(code + " 缺少必填指标");
    return out;
  }

  /** 重复执行同一张单时比较已落库的结构化值，而不是只比较摘要文本。 */
  Map<String, BigDecimal> savedValues(String oid) {
    var out = new TreeMap<String, BigDecimal>();
    for (var r :
        d.db.queryForList("select metric_code,numeric_value from lab_value where order_id=?", oid))
      out.put(st(r, "metric_code"), (BigDecimal) r.get("numeric_value"));
    return out;
  }
}
