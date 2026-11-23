import { defineComponent, h } from "vue";

export default defineComponent({
  name: "OAuthRegisterMenuIcon",
  render() {
    return h(
      "svg",
      {
        width: "18",
        height: "18",
        viewBox: "0 0 24 24",
        fill: "none",
        stroke: "currentColor",
        "stroke-width": "2",
        "stroke-linecap": "round",
        "stroke-linejoin": "round",
        "aria-hidden": "true",
        style: {
          display: "block",
          width: "18px",
          height: "18px",
          flexShrink: "0",
        },
      },
      [
        h("rect", { x: "3", y: "5", width: "11", height: "14", rx: "2.5" }),
        h("path", { d: "M6.5 12h4" }),
        h("circle", { cx: "17", cy: "12", r: "3.2" }),
        h("path", { d: "M19.4 14.2 21.4 16.2" }),
      ],
    );
  },
});
