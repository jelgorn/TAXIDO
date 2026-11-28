// Populate only with fingerprints of the independently signed Customer APKs deployed on this host.
export function GET() {
  const targets = [
    ["eu.taxido.customer", process.env.TAXIDO_CUSTOMER_RELEASE_SHA256],
    ["eu.taxido.customer.debug", process.env.TAXIDO_CUSTOMER_DEBUG_SHA256],
  ];
  const statements = targets.flatMap(([packageName, value]) => {
    if (!value) return [];
    const fingerprints = value.split(",").map((item) => item.trim());
    if (fingerprints.some((item) => !/^([0-9A-F]{2}:){31}[0-9A-F]{2}$/.test(item)))
      throw new Error("Invalid Customer signing certificate fingerprint");
    return [{ relation: ["delegate_permission/common.handle_all_urls"], target: {
      namespace: "android_app", package_name: packageName, sha256_cert_fingerprints: fingerprints,
    } }];
  });
  return Response.json(statements, { headers: { "Cache-Control": "no-store" } });
}
