package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

public class ParityItem extends ParityBase<ParityItem> {
    public static final String _name = "parity.item";
    public static final String _description = "Parity item catalog";
    public static final String _order = "rank asc, name asc";
    public static final Field<String> name = fields.Char().required()
            .label("Item Name").help("Display name for the parity item").index();
    public static final Field<Integer> rank = fields.Integer().defaultValue(10);
    public static final Field<String> secret = fields.Char().copy(false);
    public static final Field<Integer> partner_id = fields.Many2one(ParityPartner.class)
            .domain("[('active', '=', True)]").context("{'default_active': True}");
    public static final Field<List<Integer>> line_ids =
            fields.One2many(ParityLine.class, "item_id");
    public static final Field<List<Integer>> tag_ids =
            fields.Many2many(ParityTag.class).inverse("item_ids");
    public static final Field<String> date_value = fields.Date();
    public static final Field<String> datetime_value = fields.DateTime();
    public static final Field<String> ref_value = fields.Reference();
    public static final Field<String> priority = fields.Priority();
    public static final Field<Object> properties = fields.Properties();
    public static final Field<String> partner_name =
            fields.Char().related("partner_id.name").store(false);
    public static final Field<String> partner_email =
            fields.Char().related("partner_id.email");
    public static final Field<String> partner_code =
            fields.Char().related("partner_id.code").readonly(false);
}
