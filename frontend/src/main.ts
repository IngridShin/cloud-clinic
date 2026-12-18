import { createApp } from "vue";
import App from "./App.vue";
import "./style.css";
import { router } from "./router";
// 浏览器启动入口：在 #app 挂载 Vue，把页面地址交给路由解析。实际业务页面从 views/ClinicView.vue 读起。
createApp(App).use(router).mount("#app");
