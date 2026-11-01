const fs = require("fs"),
  path = require("path"),
  http = require("http");
const root = path.resolve(__dirname, "..");
const esbuild = require(path.join(root, "node_modules/esbuild")),
  postcss = require(path.join(root, "node_modules/postcss")),
  tailwind = require(
    require.resolve("@tailwindcss/postcss", { paths: [root] }),
  );
const manifest = JSON.parse(
  fs.readFileSync(path.join(root, "docs/assets.json"), "utf8"),
);
const maps = {
  "467300097420574720": "home",
  467323986955612160: "ride",
  "467324095969787904": "confirm",
  "467324102408015872": "auth",
  "467351774039261184": "active",
  "467351780427173888": "rides",
  "467351606350987264": "account",
  "467351786668318720": "help",
  "467351612558548992": "driver",
  "467351998065414144": "legal",
};
const out = path.join(root, ".reference/built");
fs.mkdirSync(out, { recursive: true });
(async () => {
  for (const [id, page] of Object.entries(maps)) {
    const dir = path.join(root, ".reference", id),
      entry = path.join(dir, "entry.tsx");
    fs.writeFileSync(
      entry,
      `import React from 'react';import {createRoot} from 'react-dom/client';import {Taxido} from './src/components/generated/Taxido';createRoot(document.getElementById('root')!).render(<Taxido initial='${page}' initialBookingStep={${page === "ride" ? 2 : 1}}/>);`,
    );
    const result = await esbuild.build({
      entryPoints: [entry],
      bundle: true,
      write: false,
      external: ["/assets/*"],
      outdir: out,
      jsx: "automatic",
      nodePaths: [path.join(root, "node_modules")],
      plugins: [
        {
          name: "asset-bytes",
          setup(build) {
            build.onLoad({ filter: /\.(tsx|css)$/ }, (args) => {
              let contents = fs.readFileSync(args.path, "utf8");
              for (const [url, asset] of Object.entries(manifest))
                contents = contents.split(url).join(asset.path);
              return {
                contents,
                loader: args.path.endsWith("css") ? "css" : "tsx",
                resolveDir: path.dirname(args.path),
              };
            });
          },
        },
      ],
    });
    fs.writeFileSync(
      path.join(out, id + ".js"),
      result.outputFiles.find((f) => f.path.endsWith(".js")).text,
    );
    let css = fs
      .readFileSync(path.join(dir, "src/index.css"), "utf8")
      .replace(/@import url\([^;]+;\s*/, "")
      .replace(/@import 'tailwindcss';/, "")
      .replace(/@plugin "tailwindcss-animate";/, "");
    css =
      "@import 'tailwindcss';\n" +
      css +
      result.outputFiles.find((f) => f.path.endsWith(".css")).text +
      "\n#root{width:100%;}";
    const compiled = await postcss([tailwind()]).process(css, {
      from: path.join(root, "src/app/reference.css"),
    });
    fs.writeFileSync(path.join(out, id + ".css"), compiled.css);
  }
  http
    .createServer((req, res) => {
      let file;
      const url = new URL(req.url, "http://127.0.0.1");
      if (url.pathname.startsWith("/assets/"))
        file = path.join(root, "public", url.pathname);
      else if (/\.(js|css)$/.test(url.pathname))
        file = path.join(out, path.basename(url.pathname));
      else {
        const id = url.pathname.split("/")[1];
        if (!maps[id]) {
          res.writeHead(404).end();
          return;
        }
        res.setHeader("Content-Type", "text/html");
        res.end(
          `<!DOCTYPE html><html lang="sk"><head><meta name="viewport" content="width=device-width,initial-scale=1"><link rel="stylesheet" href="/${id}.css"></head><body><div id="root"></div><script src="/${id}.js"></script></body></html>`,
        );
        return;
      }
      try {
        const ext = path.extname(file);
        res.setHeader(
          "Content-Type",
          {
            ".js": "text/javascript",
            ".css": "text/css",
            ".png": "image/png",
            ".webp": "image/webp",
            ".ttf": "font/ttf",
          }[ext] || "application/octet-stream",
        );
        res.end(fs.readFileSync(file));
      } catch {
        res.writeHead(404).end();
      }
    })
    .listen(4174, "127.0.0.1", () =>
      console.log("Exact pinned source references at http://127.0.0.1:4174"),
    );
})();
