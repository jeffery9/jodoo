const sdk = {};
  const MODEL = "ir.attachment";

  /** Only root-relative numeric download links are ever emitted. */
  function downloadUrl(id) {
    const text = String(id == null ? "" : id).trim();
    return /^[1-9][0-9]*$/.test(text) ? "/web/content/" + text : null;
  }

  /** DOM-free attachment manager over the web dataset and /web/content routes. */
  class AttachmentManager {
    constructor(client) { this.client = client; }

    list(resModel, resId) {
      if (!resModel || !resId || !this.client) return Promise.resolve([]);
      return this.client.searchRead(MODEL,
        [["res_model", "=", resModel], ["res_id", "=", resId]],
        ["name", "mimetype", "file_size"], "id asc", 100, 0)
        .then((d) => (d && d.records) || [])
        .catch(() => []);
    }

    upload(resModel, resId, name, datas, mimetype) {
      if (!this.client) return Promise.reject(new Error("RPC client is required"));
      if (!name || typeof name !== "string") throw new Error("attachment name is required");
      if (!datas || typeof datas !== "string") throw new Error("base64 datas are required");
      return this.client.controller("POST", "/web/content", {
        name: name, res_model: resModel || null, res_id: resId || null,
        datas: datas, mimetype: mimetype || null
      });
    }

    /** Reads a browser File into base64 and uploads it; returns the created descriptor. */
    uploadFile(resModel, resId, file) {
      if (!file || !file.name) return Promise.reject(new Error("file is required"));
      if (typeof FileReader === "undefined")
        return Promise.reject(new Error("FileReader is required"));
      return new Promise((resolve, reject) => {
        const reader = new FileReader();
        reader.onerror = () => reject(new Error("cannot read file"));
        reader.onload = () => {
          const text = String(reader.result || "");
          const comma = text.indexOf(",");
          const base64 = comma >= 0 ? text.slice(comma + 1) : text;
          resolve(this.upload(resModel, resId, file.name, base64,
            file.type || "application/octet-stream"));
        };
        reader.readAsDataURL(file);
      });
    }

    downloadUrl(id) { return downloadUrl(id); }
  }

  sdk.AttachmentManager = AttachmentManager;
  const Attachment = { MODEL: MODEL, downloadUrl: downloadUrl };
  sdk.Attachment = Attachment;

export { AttachmentManager, Attachment };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
