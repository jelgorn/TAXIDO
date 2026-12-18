export const loopbackBrowser = {
  proxy: { server: "http://127.0.0.1:1", bypass: "127.0.0.1,localhost,[::1]" },
  launchOptions: {
    args: ["--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1"],
  },
};
