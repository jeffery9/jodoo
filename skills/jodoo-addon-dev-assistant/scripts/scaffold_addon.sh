#!/usr/bin/env bash
# Scaffold a minimal Odoo-layout jodoo addon with compiled Java business logic.
set -euo pipefail

usage() {
  echo "usage: scaffold_addon.sh <addon-name> [--author <name>] [--depends <a,b>] [--path <root>]" >&2
  exit 2
}

[ "$#" -ge 1 ] || usage
NAME="$1"
shift
AUTHOR="jodoo"
DEPENDS="web"
ROOT="addons"

while [ "$#" -gt 0 ]; do
  case "$1" in
    --author) [ "$#" -ge 2 ] || usage; AUTHOR="$2"; shift 2 ;;
    --depends) [ "$#" -ge 2 ] || usage; DEPENDS="$2"; shift 2 ;;
    --path) [ "$#" -ge 2 ] || usage; ROOT="$2"; shift 2 ;;
    *) usage ;;
  esac
done

if [[ ! "$NAME" =~ ^[a-z][a-z0-9_]*$ ]]; then
  echo "FAIL: addon name must match [a-z][a-z0-9_]*" >&2
  exit 1
fi
TARGET="$ROOT/$NAME"
if [ -e "$TARGET" ]; then
  echo "FAIL: target already exists: $TARGET" >&2
  exit 1
fi
PASCAL="$(echo "$NAME" | awk -F_ '{for (i=1;i<=NF;i++) printf toupper(substr($i,1,1)) substr($i,2)}')"
DEPENDS_TOML="$(echo "$DEPENDS" | awk -F, '{printf "["; for(i=1;i<=NF;i++) printf "%s\"%s\"", (i>1?", ":""), $i; printf "]"}')"

mkdir -p "$TARGET/models" "$TARGET/controllers" "$TARGET/views" "$TARGET/data" \
         "$TARGET/security" "$TARGET/i18n" "$TARGET/icons" \
         "$TARGET/static/description" "$TARGET/static/src/css" "$TARGET/static/src/js"

cat > "$TARGET/manifest.toml" <<EOF
name = "$NAME"
version = "1.0"
summary = "$PASCAL addon"
short_desc = "$PASCAL"
description = "Odoo-style addon for the jodoo runtime"
author = "$AUTHOR"
license = "AGPL-3"
category = "Uncategorized"
application = true
installable = true
sequence = 100
auto_install = false
depends = $DEPENDS_TOML
data = ["views/${NAME}_views.xml"]
code = ["jodoo.addons.$NAME.models.${PASCAL}Models", "jodoo.addons.$NAME.controllers.${PASCAL}Controllers"]
assets.js = ["static/src/js/${NAME}.js"]
EOF

cat > "$TARGET/README.rst" <<EOF
$PASCAL
=======

Odoo-style addon for jodoo with compiled Java business logic.

Install on demand through \`POST /admin {"action":"enable_module","module":"$NAME"}\`
or \`ir.module.module.button_immediate_install\`.
EOF

cat > "$TARGET/DESCRIPTION.rst" <<EOF
$PASCAL addon for the jodoo runtime.
EOF

cat > "$TARGET/models/${PASCAL}Models.java" <<EOF
package jodoo.addons.$NAME.models;

import jodoo.core.Call;
import jodoo.core.FieldDef;
import jodoo.core.FieldType;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;

import java.util.List;
import java.util.Map;

/** Compiled Java models and method layers for the $NAME addon. */
public final class ${PASCAL}Models implements AddonCode {
    @Override
    public String addon() { return "$NAME"; }

    @Override
    public List<ModelSpec> models() {
        return List.of(new ModelSpec("$NAME.record", "name", List.of(
                FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build(),
                FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())));
    }

    @Override
    public List<MethodSpec> methods() {
        return List.of(new MethodSpec("$NAME.record", "create", this::createRecord));
    }

    @SuppressWarnings("unchecked")
    private Object createRecord(Call call, Object... args) throws Exception {
        Map<String, Object> vals = args.length > 0 && args[0] instanceof Map<?, ?> m
                ? new java.util.LinkedHashMap<>((Map<String, Object>) m)
                : new java.util.LinkedHashMap<>();
        vals.put("name", String.valueOf(vals.getOrDefault("name", "")).trim());
        Object[] next = args.clone();
        next[0] = vals;
        return call.invokeSuper(next);
    }
}
EOF

cat > "$TARGET/controllers/${PASCAL}Controllers.java" <<EOF
package jodoo.addons.$NAME.controllers;

import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;

import java.util.List;
import java.util.Map;

/** Compiled Java HTTP controllers for the $NAME addon. */
public final class ${PASCAL}Controllers implements AddonCode {
    @Override
    public String addon() { return "$NAME"; }

    @Override
    public List<AddonController> controllers() {
        return List.of(AddonController.code("$NAME", "/$NAME/ping", List.of("GET"),
                "none", "json", null,
                (Env env, AddonController.Request req) -> Map.of("status", "ok", "addon", "$NAME")));
    }
}
EOF

cat > "$TARGET/views/${NAME}_views.xml" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<odoo>
  <record id="menu_${NAME}" model="ir.ui.menu">
    <field name="name">$PASCAL</field>
  </record>
  <record id="action_${NAME}_record" model="ir.actions.act_window">
    <field name="name">$PASCAL Records</field>
    <field name="res_model">$NAME.record</field>
    <field name="view_mode">list,form</field>
  </record>
  <record id="view_${NAME}_list" model="ir.ui.view">
    <field name="name">$NAME.record.list</field>
    <field name="model">$NAME.record</field>
    <field name="type">list</field>
    <field name="arch"><list><field name="name"/><field name="active"/></list></field>
  </record>
</odoo>
EOF

cat > "$TARGET/security/ir.model.access.csv" <<EOF
id,name,model_id:id,group_id:id,perm_read,perm_write,perm_create,perm_unlink
access_${NAME}_record,${NAME}.record,${NAME}.model_${NAME}_record,,1,1,1,1
EOF

cat > "$TARGET/static/description/index.html" <<EOF
<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><title>$PASCAL</title></head>
<body><h1>$PASCAL</h1><p>Odoo-style addon for jodoo.</p></body></html>
EOF

cat > "$TARGET/static/src/js/${NAME}.js" <<EOF
(function () {
  "use strict";
  odoo.define("$NAME.client", ["web.app"], function (app) {
    app.notify("$PASCAL addon loaded", "info");
  });
})();
EOF

echo "Created $TARGET"
echo "Next: add a 1:1 Gherkin scenario to addons/$NAME/tests/features/<slug>.feature and @Test to"
echo "      addons/$NAME/tests/java/jodoo/addons/$NAME/<Name>BddTest.java, declare both in"
echo "      manifest.toml [tests] (features = [...], java = [...]),"
echo "      then run ./run-tests.sh and bash skills/jodoo-addon-dev-assistant/scripts/verify_addon.sh $TARGET"
