import { definePlugin } from "@halo-dev/console-shared";
import { markRaw } from "vue";
import MenuIcon from "./components/MenuIcon";
import BindingsView from "./views/BindingsView.vue";
import "./style.css";

export default definePlugin({
  components: {},
  routes: [
    {
      parentName: "ToolsRoot",
      route: {
        path: "oauth-register",
        name: "OAuthRegister",
        component: BindingsView,
        meta: {
          title: "OAuth 注册对照表",
          searchable: true,
          menu: {
            name: "OAuth 注册对照表",
            group: "tool",
            icon: markRaw(MenuIcon),
            priority: 91,
          },
        },
      },
    },
  ],
  ucRoutes: [],
  extensionPoints: {},
});
