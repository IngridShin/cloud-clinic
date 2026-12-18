import { createRouter, createWebHashHistory } from "vue-router";
import ClinicView from "../views/ClinicView.vue";
// 使用 URL 的 # 后缀保存当前页签。页面刷新不会让服务器误以为 /records 是另一个后端接口。
export const router = createRouter({
  history: createWebHashHistory(),
  routes: [{ path: "/:tab?", component: ClinicView }],
});
