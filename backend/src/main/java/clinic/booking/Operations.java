package clinic.booking;
import clinic.common.*;import clinic.identity.Identity.Actor;import static clinic.common.Data.*;import static clinic.common.Web.*;import java.util.*;import java.util.function.Supplier;import org.springframework.dao.DuplicateKeyException;import org.springframework.stereotype.Service;import org.springframework.http.*;
@Service public class Operations {
 final Data d;public Operations(Data d){this.d=d;}
 static Object norm(Object v){if(v instanceof Map<?,?> m){var r=new TreeMap<String,Object>();m.forEach((k,x)->r.put(k.toString(),norm(x)));return r;}if(v instanceof List<?> l)return l.stream().map(Operations::norm).toList();return v;}
 public ResponseEntity<?> execute(Actor a,String key,String action,Map<String,Object>args,int success,Supplier<Map<String,Object>>work){return execute(a,key,action,args,success,work,()->{});}
 public ResponseEntity<?> execute(Actor a,String key,String action,Map<String,Object>args,int success,Supplier<Map<String,Object>>work,Runnable failed){
 if(key==null||!key.matches("[a-zA-Z0-9_-]{1,80}"))throw Problem.bad("Idempotency-Key");String hash=sha(action+"|"+d.encode(norm(args)));try{d.tx.executeWithoutResult(t->d.db.update("insert into operation_log(actor_id,op_key,fingerprint,status) values(?,?,?,'PROCESSING')",a.id(),key,hash));}catch(DuplicateKeyException ignored){}
 try{return d.tx.execute(t->{var r=lock(a,key,hash);if(!"PROCESSING".equals(r.get("status")))return replay(r);var val=work.get();save(a,key,"SUCCEEDED",success,"OK",val);return reply(success,"OK",val);});}
 catch(Problem e){if(e.code.equals("KEY_CONFLICT"))throw e;return d.tx.execute(t->{var r=lock(a,key,hash);if(!"PROCESSING".equals(r.get("status")))return replay(r);failed.run();var val=m("message",e.getMessage());save(a,key,"FAILED",e.status,e.code,val);return reply(e.status,e.code,val);});}
 }
 Map<String,Object> lock(Actor a,String k,String h){var r=d.one("select * from operation_log where actor_id=? and op_key=? for update",a.id(),k);if(!h.equals(r.get("fingerprint")))throw Problem.conflict("KEY_CONFLICT","此键已用于另一请求；请核对原操作。");return r;}
 void save(Actor a,String k,String status,int http,String code,Map<String,Object> val){d.db.update("update operation_log set status=?,http_status=?,result_json=? where actor_id=? and op_key=?",status,http,d.encode(m("code",code,"data",val)),a.id(),k);}
 ResponseEntity<?> replay(Map<String,Object>r){var doc=d.decode(st(r,"result_json"));return reply(((Number)r.get("http_status")).intValue(),st(doc,"code"),doc.get("data"));}
 public Map<String,Object> get(Actor a,String k){var r=d.one("select status,result_json from operation_log where actor_id=? and op_key=?",a.id(),k);var out=m("status",r.get("status"));if(r.get("result_json")!=null){var v=d.decode(st(r,"result_json"));out.put("result",v.get("data"));out.put("errorCode","FAILED".equals(r.get("status"))?v.get("code"):null);if(v.get("data") instanceof Map<?,?> x){for(String f:List.of("appointmentId","holdId","oldId","newId"))if(x.containsKey(f)){out.put(f,x.get(f));if(!f.equals("oldId"))out.put("resultId",x.get(f));}}}return out;}
}
