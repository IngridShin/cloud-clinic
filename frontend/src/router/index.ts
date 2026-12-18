import { createRouter, createWebHashHistory } from "vue-router";
import ClinicView from "../views/ClinicView.vue";
export const router = createRouter({
  history: createWebHashHistory(),
  routes: [{ path: "/:tab?", component: ClinicView }],
});
