// Native ES module bridge between Odoo-style AMD modules and jodoo ES module bundles.
export const BRIDGE_VERSION = "1.0";

export function createAmdBridge(odoo) {
  if (!odoo || typeof odoo.define !== "function" || typeof odoo.requireAsync !== "function")
    throw new Error("AMD bridge requires an Odoo-style module loader");
  return {
    define(name, deps, factory) { return odoo.defineAsync(name, deps, factory); },
    require(name) { return odoo.require(name); },
    requireAsync(name) { return odoo.requireAsync(name); },
    validateManifest(manifest) { return odoo.validateManifest(manifest); }
  };
}

export default createAmdBridge;
