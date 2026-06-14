import { createApp } from "vue";
import ElButton from "element-plus/es/components/button/index.mjs";
import ElInput from "element-plus/es/components/input/index.mjs";
import ElProgress from "element-plus/es/components/progress/index.mjs";
import "element-plus/es/components/button/style/css";
import "element-plus/es/components/input/style/css";
import "element-plus/es/components/progress/style/css";
import "element-plus/es/components/message/style/css";

import App from "./App.vue";
import "./styles.css";

const app = createApp(App);

app.component(ElButton.name, ElButton);
app.component(ElInput.name, ElInput);
app.component(ElProgress.name, ElProgress);
app.mount("#app");
