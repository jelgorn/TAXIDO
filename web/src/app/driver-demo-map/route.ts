const document = `<!doctype html>
<html lang="sk"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>TAXIDO — náhľad trasy</title>
<script>window.addEventListener('message',function(e){
  if((e.source===null||(e.source===window&&e.origin===location.origin))&&typeof e.data==='string'&&e.data.length<=102000)window.taxidoMapMessage=e.data;
});</script>
<script src="/driver-demo-map.js" defer></script></head>
<body><main id="driver-demo-map"><p role="status">Načítavame Google mapu…</p></main></body></html>`;

export function GET() {
  if (process.env.TAXIDO_DEMO_DRIVER_MAP !== "true") return new Response(null, { status: 404 });
  return new Response(document, { headers: {
    "Content-Type": "text/html; charset=utf-8",
    "Cache-Control": "no-store",
    "Content-Security-Policy": "base-uri 'none'; object-src 'none'; frame-src 'none'; frame-ancestors 'none'; form-action 'none'",
  } });
}
