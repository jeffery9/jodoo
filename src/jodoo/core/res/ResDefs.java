package jodoo.core.res;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Declarative Odoo base res.* models: partners, companies, users, groups and
 * the reference/system models shipped in Odoo's base module. Opt-in via
 * {@code jodoo.core.http.RegistryPresets.withResModels}.
 */
public final class ResDefs {
    public static final String RES_PARTNER = "res.partner";
    public static final String RES_PARTNER_CATEGORY = "res.partner.category";
    public static final String RES_PARTNER_INDUSTRY = "res.partner.industry";
    public static final String RES_PARTNER_BANK = "res.partner.bank";
    public static final String RES_COMPANY = "res.company";
    public static final String RES_USERS = "res.users";
    public static final String RES_USERS_LOG = "res.users.log";
    public static final String RES_USERS_APIKEYS = "res.users.apikeys";
    public static final String RES_USERS_APIKEYS_DESCRIPTION = "res.users.apikeys.description";
    public static final String RES_USERS_APIKEYS_SHOW = "res.users.apikeys.show";
    public static final String RES_USERS_APIKEYS_LOG = "res.users.apikeys.log";
    public static final String RES_USERS_SETTINGS = "res.users.settings";
    public static final String RES_USERS_DELETION = "res.users.deletion";
    public static final String RES_USERS_IDENTITYCHECK = "res.users.identitycheck";
    public static final String RES_GROUPS = "res.groups";
    public static final String RES_GROUPS_PRIVILEGE = "res.groups.privilege";
    public static final String RES_BANK = "res.bank";
    public static final String RES_COUNTRY = "res.country";
    public static final String RES_COUNTRY_GROUP = "res.country.group";
    public static final String RES_COUNTRY_STATE = "res.country.state";
    public static final String RES_CURRENCY = "res.currency";
    public static final String RES_CURRENCY_RATE = "res.currency.rate";
    public static final String RES_LANG = "res.lang";
    public static final String RES_DEVICE_LOG = "res.device.log";
    public static final String RES_DEVICE = "res.device";
    public static final String RES_CONFIG = "res.config";
    public static final String RES_CONFIG_SETTINGS = "res.config.settings";
    public static final String CHANGE_PASSWORD_WIZARD = "change.password.wizard";
    public static final String CHANGE_PASSWORD_USER = "change.password.user";
    public static final String CHANGE_PASSWORD_OWN = "change.password.own";

    public static final String FORMAT_ADDRESS_MIXIN = "format.address.mixin";
    public static final String FORMAT_VAT_LABEL_MIXIN = "format.vat.label.mixin";

    public static final String ADDRESS_FORMAT =
            "%(street)s\n%(street2)s\n%(city)s %(state_code)s %(zip)s\n%(country_name)s";

    private ResDefs() {}

    public static List<String> names() {
        return List.of(RES_PARTNER, RES_PARTNER_CATEGORY, RES_PARTNER_INDUSTRY, RES_PARTNER_BANK,
                RES_COMPANY, RES_USERS, RES_USERS_LOG, RES_USERS_APIKEYS,
                RES_USERS_APIKEYS_DESCRIPTION, RES_USERS_APIKEYS_SHOW, RES_USERS_APIKEYS_LOG,
                RES_USERS_SETTINGS,
                RES_USERS_DELETION, RES_USERS_IDENTITYCHECK, RES_GROUPS, RES_GROUPS_PRIVILEGE,
                RES_BANK, RES_COUNTRY, RES_COUNTRY_GROUP, RES_COUNTRY_STATE, RES_CURRENCY,
                RES_CURRENCY_RATE, RES_LANG, RES_DEVICE_LOG, RES_DEVICE, RES_CONFIG,
                RES_CONFIG_SETTINGS, CHANGE_PASSWORD_WIZARD, CHANGE_PASSWORD_USER,
                CHANGE_PASSWORD_OWN);
    }

    public static boolean isResModel(String name) { return name != null && names().contains(name); }

    public static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>();
        out.add(addressMixin());
        out.add(vatLabelMixin());
        out.add(partner());
        out.add(partnerCategory());
        out.add(partnerIndustry());
        out.add(partnerBank());
        out.add(company());
        out.add(users());
        out.add(usersLog());
        out.add(usersApikeys());
        out.add(usersApikeysDescription());
        out.add(usersApikeysShow());
        out.add(usersApikeysLog());
        out.add(usersSettings());
        out.add(usersDeletion());
        out.add(usersIdentitycheck());
        out.add(groups());
        out.add(groupsPrivilege());
        out.add(bank());
        out.add(country());
        out.add(countryGroup());
        out.add(countryState());
        out.add(currency());
        out.add(currencyRate());
        out.add(lang());
        out.add(deviceLog());
        out.add(device());
        out.add(config());
        out.add(configSettings());
        out.add(changePasswordWizard());
        out.add(changePasswordUser());
        out.add(changePasswordOwn());
        out.add(attachmentCompany());
        out.add(sequenceCompany());
        out.add(menuGroups());
        out.add(fieldGroups());
        return out;
    }

    /** Odoo base extension attaching group visibility to ir.model.fields when res.* is enabled. */
    private static ModelDef fieldGroups() {
        return ModelDef.define("base", "ir.model.fields")
                .inherit("ir.model.fields")
                .field(FieldDef.of("groups_id", FieldType.MANY2MANY).label("Groups")
                        .comodel(RES_GROUPS).build())
                .build();
    }

    /** Odoo base extension attaching a company to ir.attachment when res.* is enabled. */
    private static ModelDef attachmentCompany() {
        return ModelDef.define("base", "ir.attachment")
                .inherit("ir.attachment")
                .field(FieldDef.of("company_id", FieldType.MANY2ONE).label("Company")
                        .comodel(RES_COMPANY).ondelete("set_null").build())
                .build();
    }

    /** Odoo base extension attaching group visibility to ir.ui.menu when res.* is enabled. */
    private static ModelDef menuGroups() {
        return ModelDef.define("base", "ir.ui.menu")
                .inherit("ir.ui.menu")
                .field(FieldDef.of("groups_id", FieldType.MANY2MANY).label("Groups")
                        .comodel(RES_GROUPS).build())
                .build();
    }

    /** Odoo base extension making ir.sequence company-scoped when res.* is enabled. */
    private static ModelDef sequenceCompany() {
        return ModelDef.define("base", jodoo.core.ir.SequenceService.MODEL)
                .inherit(jodoo.core.ir.SequenceService.MODEL)
                .field(FieldDef.of("company_id", FieldType.MANY2ONE).label("Company")
                        .comodel(RES_COMPANY).ondelete("cascade").build())
                .build();
    }

    // ---------- address and vat label mixins (AbstractModel) ----------

    private static ModelDef addressMixin() {
        return ModelDef.mixin("base", FORMAT_ADDRESS_MIXIN)
                .method("display_address", (c, a) -> PartnerService.displayAddress(Env.of(c.env), c.ids.get(0)))
                .build();
    }

    private static ModelDef vatLabelMixin() {
        return ModelDef.mixin("base", FORMAT_VAT_LABEL_MIXIN)
                .method("get_vat_label", (c, a) -> PartnerService.vatLabel(Env.of(c.env), c.ids.get(0)))
                .build();
    }

    // ---------- res.partner ----------

    private static ModelDef partner() {
        return ModelDef.define("base", RES_PARTNER)
                .inherit(FORMAT_ADDRESS_MIXIN, FORMAT_VAT_LABEL_MIXIN)
                .recName("complete_name")
                .recNamesSearch("complete_name", "email", "ref", "vat", "company_registry")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").build())
                .field(FieldDef.of("complete_name", FieldType.CHAR).label("Complete Name")
                        .compute("if(parent_id, parent_id.complete_name + ' / ' + name, name)")
                        .store(false).build())
                .field(FieldDef.of("parent_name", FieldType.CHAR).label("Parent Name")
                        .compute("parent_id.name").store(false).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).label("Parent")
                        .comodel(RES_PARTNER).build())
                .field(FieldDef.of("child_ids", FieldType.ONE2MANY).label("Children")
                        .comodel(RES_PARTNER).inverse("parent_id").build())
                .field(FieldDef.of("ref", FieldType.CHAR).label("Reference").build())
                .field(FieldDef.of("lang", FieldType.SELECTION).label("Language").selection(langs()).build())
                .field(FieldDef.of("tz", FieldType.CHAR).label("Time Zone").build())
                .field(FieldDef.of("vat", FieldType.CHAR).label("VAT Number").build())
                .field(FieldDef.of("vat_label", FieldType.CHAR).label("VAT Label")
                        .compute("country_id.vat_label").store(false).build())
                .field(FieldDef.of("company_registry", FieldType.CHAR).label("Company Registry").build())
                .field(FieldDef.of("website", FieldType.CHAR).label("Website").build())
                .field(FieldDef.of("comment", FieldType.HTML).label("Notes").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())
                .field(FieldDef.of("employee", FieldType.BOOLEAN).label("Employee").defaultValue(false).build())
                .field(FieldDef.of("function", FieldType.CHAR).label("Job Position").build())
                .field(FieldDef.of("type", FieldType.SELECTION).label("Type")
                        .selection("contact", "invoice", "delivery", "other")
                        .defaultValue("contact").build())
                .field(FieldDef.of("street", FieldType.CHAR).label("Street").build())
                .field(FieldDef.of("street2", FieldType.CHAR).label("Street 2").build())
                .field(FieldDef.of("zip", FieldType.CHAR).label("Zip").build())
                .field(FieldDef.of("city", FieldType.CHAR).label("City").build())
                .field(FieldDef.of("state_id", FieldType.MANY2ONE).label("State")
                        .comodel(RES_COUNTRY_STATE).ondelete("restrict").build())
                .field(FieldDef.of("country_id", FieldType.MANY2ONE).label("Country")
                        .comodel(RES_COUNTRY).ondelete("restrict").build())
                .field(FieldDef.of("country_code", FieldType.CHAR).label("Country Code")
                        .compute("country_id.code").store(false).build())
                .field(FieldDef.of("partner_latitude", FieldType.FLOAT).label("Latitude").build())
                .field(FieldDef.of("partner_longitude", FieldType.FLOAT).label("Longitude").build())
                .field(FieldDef.of("email", FieldType.CHAR).label("Email").build())
                .field(FieldDef.of("email_formatted", FieldType.CHAR).label("Formatted Email")
                        .compute("if(email, if(name, name + ' <' + email + '>', email), name)")
                        .store(false).build())
                .field(FieldDef.of("phone", FieldType.CHAR).label("Phone").build())
                .field(FieldDef.of("mobile", FieldType.CHAR).label("Mobile").build())
                .field(FieldDef.of("is_company", FieldType.BOOLEAN).label("Is a Company").defaultValue(false).build())
                .field(FieldDef.of("company_type", FieldType.SELECTION).label("Company Type")
                        .selection("person", "company").defaultValue("person").build())
                .field(FieldDef.of("color", FieldType.INTEGER).label("Color").defaultValue(0).build())
                .field(FieldDef.of("contact_address", FieldType.TEXT).label("Full Address").build())
                .field(FieldDef.of("commercial_company_name", FieldType.CHAR).label("Commercial Company Name").build())
                .field(FieldDef.of("company_name", FieldType.CHAR).label("Company Name").build())
                .field(FieldDef.of("barcode", FieldType.CHAR).label("Barcode").build())
                .field(FieldDef.of("image_1920", FieldType.IMAGE).label("Image").build())
                .field(FieldDef.of("bank_ids", FieldType.ONE2MANY).label("Banks")
                        .comodel(RES_PARTNER_BANK).inverse("partner_id").build())
                .field(FieldDef.of("category_id", FieldType.MANY2MANY).label("Tags")
                        .comodel(RES_PARTNER_CATEGORY).build())
                .field(FieldDef.of("industry_id", FieldType.MANY2ONE).label("Industry")
                        .comodel(RES_PARTNER_INDUSTRY).build())
                .field(FieldDef.of("user_ids", FieldType.ONE2MANY).label("Users")
                        .comodel(RES_USERS).inverse("partner_id").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE).label("Company").comodel(RES_COMPANY).build())
                .field(FieldDef.of("commercial_partner_id", FieldType.MANY2ONE).label("Commercial Partner")
                        .comodel(RES_PARTNER).build())
                .method("_check_name", (c, a) -> {
                    for (int id : c.ids) PartnerService.checkName(Env.of(c.env), id);
                    return true;
                })
                .method("_check_parent", (c, a) -> {
                    for (int id : c.ids) PartnerService.checkParent(Env.of(c.env), id);
                    return true;
                })
                .method("get_commercial_partner",
                        (c, a) -> PartnerService.commercialPartner(Env.of(c.env), c.ids.get(0)))
                .method("display_address",
                        (c, a) -> PartnerService.displayAddress(Env.of(c.env), c.ids.get(0)))
                .constraint(List.of("name", "type"), "_check_name")
                .constraint(List.of("parent_id"), "_check_parent")
                .build();
    }

    private static ModelDef partnerCategory() {
        return ModelDef.define("base", RES_PARTNER_CATEGORY)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("color", FieldType.INTEGER).label("Color").defaultValue(0).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).label("Parent")
                        .comodel(RES_PARTNER_CATEGORY).ondelete("cascade").build())
                .field(FieldDef.of("child_ids", FieldType.ONE2MANY).label("Children")
                        .comodel(RES_PARTNER_CATEGORY).inverse("parent_id").build())
                .field(FieldDef.of("parent_path", FieldType.CHAR).label("Parent Path").build())
                .field(FieldDef.of("partner_ids", FieldType.MANY2MANY).label("Partners")
                        .comodel(RES_PARTNER).build())
                .build();
    }

    private static ModelDef partnerIndustry() {
        return ModelDef.define("base", RES_PARTNER_INDUSTRY)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").build())
                .field(FieldDef.of("full_name", FieldType.CHAR).label("Full Name").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())
                .build();
    }

    private static ModelDef partnerBank() {
        return ModelDef.define("base", RES_PARTNER_BANK)
                .recName("acc_number")
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())
                .field(FieldDef.of("acc_number", FieldType.CHAR).label("Account Number").required(true).build())
                .field(FieldDef.of("sanitized_acc_number", FieldType.CHAR).label("Sanitized Account Number").readonly(true).build())
                .field(FieldDef.of("acc_holder_name", FieldType.CHAR).label("Account Holder Name").build())
                .field(FieldDef.of("clearing_number", FieldType.CHAR).label("Clearing Number").build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).label("Partner")
                        .comodel(RES_PARTNER).required(true).ondelete("cascade").build())
                .field(FieldDef.of("bank_id", FieldType.MANY2ONE).label("Bank")
                        .comodel(RES_BANK).ondelete("set_null").build())
                .field(FieldDef.of("bank_name", FieldType.CHAR).label("Bank Name")
                        .compute("bank_id.name").store(false).build())
                .field(FieldDef.of("bank_bic", FieldType.CHAR).label("Bank BIC")
                        .compute("bank_id.bic").store(false).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).label("Sequence").defaultValue(10).build())
                .field(FieldDef.of("currency_id", FieldType.MANY2ONE).label("Currency")
                        .comodel(RES_CURRENCY).ondelete("set_null").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE).label("Company")
                        .comodel(RES_COMPANY).build())
                .field(FieldDef.of("country_code", FieldType.CHAR).label("Country Code")
                        .compute("partner_id.country_code").store(false).build())
                .field(FieldDef.of("allow_out_payment", FieldType.BOOLEAN).label("Allow Outgoing Payments").defaultValue(false).build())
                .field(FieldDef.of("note", FieldType.TEXT).label("Note").build())
                .build();
    }

    // ---------- res.company ----------

    private static ModelDef company() {
        return ModelDef.define("base", RES_COMPANY)
                .inherit(FORMAT_ADDRESS_MIXIN, FORMAT_VAT_LABEL_MIXIN)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).label("Sequence").defaultValue(10).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).label("Parent")
                        .comodel(RES_COMPANY).ondelete("restrict").build())
                .field(FieldDef.of("child_ids", FieldType.ONE2MANY).label("Children")
                        .comodel(RES_COMPANY).inverse("parent_id").ondelete("restrict").build())
                .field(FieldDef.of("parent_path", FieldType.CHAR).label("Parent Path").build())
                .field(FieldDef.of("root_id", FieldType.MANY2ONE).label("Root").comodel(RES_COMPANY).build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).label("Partner")
                        .comodel(RES_PARTNER).required(true).ondelete("restrict").build())
                .field(FieldDef.of("report_header", FieldType.HTML).label("Report Header").build())
                .field(FieldDef.of("report_footer", FieldType.HTML).label("Report Footer").build())
                .field(FieldDef.of("company_details", FieldType.HTML).label("Company Details").build())
                .field(FieldDef.of("logo", FieldType.BINARY).label("Logo").build())
                .field(FieldDef.of("currency_id", FieldType.MANY2ONE).label("Currency")
                        .comodel(RES_CURRENCY).required(true).build())
                .field(FieldDef.of("user_ids", FieldType.MANY2MANY).label("Users").comodel(RES_USERS).build())
                .field(FieldDef.of("street", FieldType.CHAR).label("Street").build())
                .field(FieldDef.of("street2", FieldType.CHAR).label("Street 2").build())
                .field(FieldDef.of("zip", FieldType.CHAR).label("Zip").build())
                .field(FieldDef.of("city", FieldType.CHAR).label("City").build())
                .field(FieldDef.of("state_id", FieldType.MANY2ONE).label("State")
                        .comodel(RES_COUNTRY_STATE).ondelete("restrict").build())
                .field(FieldDef.of("country_id", FieldType.MANY2ONE).label("Country")
                        .comodel(RES_COUNTRY).ondelete("restrict").build())
                .field(FieldDef.of("country_code", FieldType.CHAR).label("Country Code")
                        .compute("country_id.code").store(false).build())
                .field(FieldDef.of("bank_ids", FieldType.MANY2MANY).label("Banks")
                        .comodel(RES_PARTNER_BANK).build())
                .field(FieldDef.of("email", FieldType.CHAR).label("Email").build())
                .field(FieldDef.of("phone", FieldType.CHAR).label("Phone").build())
                .field(FieldDef.of("website", FieldType.CHAR).label("Website").build())
                .field(FieldDef.of("vat", FieldType.CHAR).label("VAT Number").build())
                .field(FieldDef.of("company_registry", FieldType.CHAR).label("Company Registry").build())
                .field(FieldDef.of("external_report_layout_id", FieldType.MANY2ONE).label("Report Layout")
                        .comodel("ir.ui.view").ondelete("set_null").build())
                .field(FieldDef.of("font", FieldType.SELECTION).label("Font")
                        .selection("Lato", "Roboto", "Open_Sans", "Montserrat", "Oswald",
                                "Raleway", "Tajawal", "Fira_Mono")
                        .defaultValue("Lato").build())
                .field(FieldDef.of("primary_color", FieldType.CHAR).label("Primary Color").build())
                .field(FieldDef.of("secondary_color", FieldType.CHAR).label("Secondary Color").build())
                .field(FieldDef.of("color", FieldType.INTEGER).label("Color").defaultValue(0).build())
                .field(FieldDef.of("layout_background", FieldType.SELECTION).label("Layout Background")
                        .selection("Blank", "Demo logo", "Custom").required(true)
                        .defaultValue("Blank").build())
                .field(FieldDef.of("layout_background_image", FieldType.BINARY).label("Layout Background Image").build())
                .method("_check_parent", (c, a) -> {
                    for (int id : c.ids) CompanyService.checkParent(Env.of(c.env), id);
                    return true;
                })
                .method("get_root", (c, a) -> CompanyService.root(Env.of(c.env), c.ids.get(0)))
                .method("display_address",
                        (c, a) -> PartnerService.displayAddress(Env.of(c.env),
                                ((Number) Env.of(c.env).read(RES_COMPANY, c.ids.get(0), "partner_id"))
                                        .intValue()))
                .constraint(List.of("parent_id"), "_check_parent")
                .build();
    }

    // ---------- res.users ----------

    private static ModelDef users() {
        return ModelDef.define("base", RES_USERS)
                .delegate(RES_PARTNER, "partner_id")
                .recName("name")
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).label("Partner")
                        .comodel(RES_PARTNER).required(true).ondelete("restrict").build())
                .field(FieldDef.of("login", FieldType.CHAR).label("Login").required(true).build())
                .field(FieldDef.of("password", FieldType.CHAR).label("Password").build())
                .field(FieldDef.of("signature", FieldType.HTML).label("Signature").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())
                .field(FieldDef.of("active_partner", FieldType.BOOLEAN).label("Active Partner")
                        .compute("partner_id.active").store(false).build())
                .field(FieldDef.of("action_id", FieldType.MANY2ONE).label("Action")
                        .comodel("ir.actions.actions").ondelete("set_null").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE).label("Company")
                        .comodel(RES_COMPANY).required(true).build())
                .field(FieldDef.of("company_ids", FieldType.MANY2MANY).label("Companies")
                        .comodel(RES_COMPANY).build())
                .field(FieldDef.of("group_ids", FieldType.MANY2MANY).label("Groups")
                        .comodel(RES_GROUPS).build())
                .field(FieldDef.of("all_group_ids", FieldType.MANY2MANY).label("All Groups")
                        .comodel(RES_GROUPS).build())
                .field(FieldDef.of("share", FieldType.BOOLEAN).label("Share").defaultValue(true).build())
                .field(FieldDef.of("role", FieldType.SELECTION).label("Role")
                        .selection("group_user", "group_system").defaultValue("group_user").build())
                .field(FieldDef.of("log_ids", FieldType.ONE2MANY).label("Logs")
                        .comodel(RES_USERS_LOG).inverse("create_uid").build())
                .field(FieldDef.of("device_ids", FieldType.ONE2MANY).label("Devices")
                        .comodel(RES_DEVICE).inverse("user_id").build())
                .field(FieldDef.of("api_key_ids", FieldType.ONE2MANY).label("API Keys")
                        .comodel(RES_USERS_APIKEYS).inverse("user_id").build())
                .field(FieldDef.of("res_users_settings_ids", FieldType.ONE2MANY).label("User Settings")
                        .comodel(RES_USERS_SETTINGS).inverse("user_id").build())
                .method("_check_login", (c, a) -> {
                    for (int id : c.ids) UserService.checkLogin(Env.of(c.env), id);
                    return true;
                })
                .method("_check_company", (c, a) -> {
                    for (int id : c.ids) UserService.checkCompany(Env.of(c.env), id);
                    return true;
                })
                .method("has_group", (c, a) -> {
                    String xmlid = String.valueOf(a[0]);
                    return UserService.hasGroup(Env.of(c.env), c.ids.get(0), xmlid);
                })
                .constraint(List.of("login"), "_check_login")
                .constraint(List.of("company_id", "company_ids"), "_check_company")
                .build();
    }

    private static ModelDef usersLog() {
        return ModelDef.define("base", RES_USERS_LOG)
                .field(FieldDef.of("create_uid", FieldType.MANY2ONE).label("Created By")
                        .comodel(RES_USERS).ondelete("set_null").build())
                .field(FieldDef.of("ip", FieldType.CHAR).label("IP Address").build())
                .field(FieldDef.of("create_date", FieldType.DATETIME).label("Created On").build())
                .build();
    }

    private static ModelDef usersApikeys() {
        return ModelDef.define("base", RES_USERS_APIKEYS)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE).label("User")
                        .comodel(RES_USERS).required(true).ondelete("cascade").build())
                .field(FieldDef.of("scope", FieldType.CHAR).label("Scope").build())
                .field(FieldDef.of("key_hash", FieldType.CHAR).label("Key Hash").mask("full").build())
                .field(FieldDef.of("create_date", FieldType.DATETIME).label("Created On").build())
                .field(FieldDef.of("expiration_date", FieldType.DATETIME).label("Expiration Date").build())
                .field(FieldDef.of("last_used", FieldType.DATETIME).label("Last Used").build())
                .build();
    }

    private static ModelDef usersApikeysLog() {
        return ModelDef.define("base", RES_USERS_APIKEYS_LOG)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("key_id", FieldType.INTEGER).label("Key").required(true).build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE).label("User").comodel(RES_USERS).build())
                .field(FieldDef.of("action", FieldType.CHAR).label("Action").required(true).build())
                .field(FieldDef.of("timestamp", FieldType.DATETIME).label("Timestamp").build())
                .field(FieldDef.of("detail", FieldType.CHAR).label("Detail").build())
                .build();
    }

    private static ModelDef usersApikeysDescription() {
        return ModelDef.define("base", RES_USERS_APIKEYS_DESCRIPTION)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("duration", FieldType.SELECTION).label("Duration")
                        .selection("7", "30", "90", "365").build())
                .field(FieldDef.of("expiration_date", FieldType.DATETIME).label("Expiration Date").build())
                .build();
    }

    private static ModelDef usersApikeysShow() {
        return ModelDef.mixin("base", RES_USERS_APIKEYS_SHOW)
                .field(FieldDef.of("id", FieldType.INTEGER).label("ID").readonly(true).build())
                .field(FieldDef.of("key", FieldType.CHAR).label("Key").readonly(true).build())
                .build();
    }

    private static ModelDef usersSettings() {
        return ModelDef.define("base", RES_USERS_SETTINGS)
                .recName("user_id")
                .field(FieldDef.of("user_id", FieldType.MANY2ONE).label("User")
                        .comodel(RES_USERS).required(true).ondelete("cascade").build())
                .field(FieldDef.of("is_dark_mode", FieldType.BOOLEAN).label("Dark Mode").defaultValue(false).build())
                .build();
    }

    private static ModelDef usersDeletion() {
        return ModelDef.define("base", RES_USERS_DELETION)
                .recName("user_id")
                .field(FieldDef.of("user_id", FieldType.MANY2ONE).label("User")
                        .comodel(RES_USERS).ondelete("set_null").build())
                .field(FieldDef.of("user_id_int", FieldType.INTEGER).label("User ID").build())
                .field(FieldDef.of("state", FieldType.SELECTION).label("Status")
                        .selection("todo", "done", "fail").defaultValue("todo").build())
                .build();
    }

    private static ModelDef usersIdentitycheck() {
        return ModelDef.define("base", RES_USERS_IDENTITYCHECK)
                .field(FieldDef.of("request", FieldType.CHAR).label("Request").readonly(true).build())
                .field(FieldDef.of("auth_method", FieldType.SELECTION).label("Authentication Method")
                        .selection("password").defaultValue("password").build())
                .field(FieldDef.of("password", FieldType.CHAR).label("Password").store(false).build())
                .build();
    }

    // ---------- res.groups ----------

    private static ModelDef groups() {
        return ModelDef.define("base", RES_GROUPS)
                .recName("full_name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("full_name", FieldType.CHAR).label("Full Name")
                        .compute("if(privilege_id, privilege_id.name + ' / ' + name, name)")
                        .store(false).build())
                .field(FieldDef.of("privilege_id", FieldType.MANY2ONE).label("Privilege")
                        .comodel(RES_GROUPS_PRIVILEGE).ondelete("set_null").build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).label("Sequence").build())
                .field(FieldDef.of("comment", FieldType.TEXT).label("Notes").build())
                .field(FieldDef.of("share", FieldType.BOOLEAN).label("Share").defaultValue(false).build())
                .field(FieldDef.of("user_ids", FieldType.MANY2MANY).label("Users").comodel(RES_USERS).build())
                .field(FieldDef.of("implied_ids", FieldType.MANY2MANY).label("Implied Groups").comodel(RES_GROUPS).build())
                .field(FieldDef.of("implied_by_ids", FieldType.MANY2MANY).label("Implied By").comodel(RES_GROUPS).build())
                .field(FieldDef.of("all_implied_ids", FieldType.MANY2MANY).label("All Implied Groups").comodel(RES_GROUPS).build())
                .field(FieldDef.of("all_implied_by_ids", FieldType.MANY2MANY).label("All Implied By")
                        .comodel(RES_GROUPS).build())
                .field(FieldDef.of("disjoint_ids", FieldType.MANY2MANY).label("Disjoint Groups").comodel(RES_GROUPS).build())
                .field(FieldDef.of("menu_access", FieldType.MANY2MANY).label("Menu Access")
                        .comodel("ir.ui.menu").build())
                .field(FieldDef.of("view_access", FieldType.MANY2MANY).label("View Access")
                        .comodel("ir.ui.view").build())
                .method("_check_implied", (c, a) -> {
                    for (int id : c.ids) GroupService.checkImplied(Env.of(c.env), List.of(id));
                    return true;
                })
                .method("implied_groups", (c, a) -> GroupService.allImplied(Env.of(c.env), c.ids.get(0)))
                .method("implying_groups", (c, a) -> GroupService.allImpliedBy(Env.of(c.env), c.ids.get(0)))
                .constraint(List.of("implied_ids"), "_check_implied")
                .build();
    }

    private static ModelDef groupsPrivilege() {
        return ModelDef.define("base", RES_GROUPS_PRIVILEGE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("description", FieldType.TEXT).label("Description").build())
                .field(FieldDef.of("placeholder", FieldType.CHAR).label("Placeholder").defaultValue("No").build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).label("Sequence").defaultValue(100).build())
                .field(FieldDef.of("group_ids", FieldType.ONE2MANY).label("Groups")
                        .comodel(RES_GROUPS).inverse("privilege_id").build())
                .build();
    }

    // ---------- reference data ----------

    private static ModelDef bank() {
        return ModelDef.define("base", RES_BANK)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("street", FieldType.CHAR).label("Street").build())
                .field(FieldDef.of("street2", FieldType.CHAR).label("Street 2").build())
                .field(FieldDef.of("zip", FieldType.CHAR).label("Zip").build())
                .field(FieldDef.of("city", FieldType.CHAR).label("City").build())
                .field(FieldDef.of("state", FieldType.MANY2ONE).label("Status")
                        .comodel(RES_COUNTRY_STATE).ondelete("set_null").build())
                .field(FieldDef.of("country", FieldType.MANY2ONE).label("Country")
                        .comodel(RES_COUNTRY).ondelete("set_null").build())
                .field(FieldDef.of("country_code", FieldType.CHAR).label("Country Code")
                        .compute("country.code").store(false).build())
                .field(FieldDef.of("email", FieldType.CHAR).label("Email").build())
                .field(FieldDef.of("phone", FieldType.CHAR).label("Phone").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())
                .field(FieldDef.of("bic", FieldType.CHAR).label("BIC").build())
                .build();
    }

    private static ModelDef country() {
        return ModelDef.define("base", RES_COUNTRY)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).label("Code").required(true).build())
                .field(FieldDef.of("address_format", FieldType.TEXT).label("Address Format").defaultValue(ADDRESS_FORMAT).build())
                .field(FieldDef.of("address_view_id", FieldType.MANY2ONE).label("Address View")
                        .comodel("ir.ui.view").ondelete("set_null").build())
                .field(FieldDef.of("currency_id", FieldType.MANY2ONE).label("Currency")
                        .comodel(RES_CURRENCY).ondelete("set_null").build())
                .field(FieldDef.of("image_url", FieldType.CHAR).label("Image URL").build())
                .field(FieldDef.of("phone_code", FieldType.INTEGER).label("Phone Code").build())
                .field(FieldDef.of("country_group_ids", FieldType.MANY2MANY).label("Country Groups")
                        .comodel(RES_COUNTRY_GROUP).build())
                .field(FieldDef.of("state_ids", FieldType.ONE2MANY).label("States")
                        .comodel(RES_COUNTRY_STATE).inverse("country_id").build())
                .field(FieldDef.of("name_position", FieldType.SELECTION).label("Name Position")
                        .selection("before", "after", "on_address", "none").build())
                .field(FieldDef.of("vat_label", FieldType.CHAR).label("VAT Label").build())
                .field(FieldDef.of("state_required", FieldType.BOOLEAN).label("State Required").defaultValue(false).build())
                .field(FieldDef.of("zip_required", FieldType.BOOLEAN).label("Zip Required").defaultValue(true).build())
                .build();
    }

    private static ModelDef countryGroup() {
        return ModelDef.define("base", RES_COUNTRY_GROUP)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).label("Code").build())
                .field(FieldDef.of("country_ids", FieldType.MANY2MANY).label("Countries").comodel(RES_COUNTRY).build())
                .build();
    }

    private static ModelDef countryState() {
        return ModelDef.define("base", RES_COUNTRY_STATE)
                .recName("name")
                .field(FieldDef.of("country_id", FieldType.MANY2ONE).label("Country")
                        .comodel(RES_COUNTRY).required(true).ondelete("cascade").build())
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).label("Code").required(true).build())
                .build();
    }

    private static ModelDef currency() {
        return ModelDef.define("base", RES_CURRENCY)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("iso_numeric", FieldType.INTEGER).label("ISO Numeric").build())
                .field(FieldDef.of("full_name", FieldType.CHAR).label("Full Name").build())
                .field(FieldDef.of("symbol", FieldType.CHAR).label("Symbol").required(true).build())
                .field(FieldDef.of("rate", FieldType.FLOAT).label("Rate").defaultValue(1.0).build())
                .field(FieldDef.of("inverse_rate", FieldType.FLOAT).label("Inverse Rate").defaultValue(1.0).build())
                .field(FieldDef.of("rate_ids", FieldType.ONE2MANY).label("Rates")
                        .comodel(RES_CURRENCY_RATE).inverse("currency_id").build())
                .field(FieldDef.of("rounding", FieldType.FLOAT).label("Rounding").defaultValue(0.01).build())
                .field(FieldDef.of("decimal_places", FieldType.INTEGER).label("Decimal Places").defaultValue(2).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())
                .field(FieldDef.of("position", FieldType.SELECTION).label("Position")
                        .selection("after", "before").defaultValue("after").build())
                .field(FieldDef.of("date", FieldType.DATE).label("Date").build())
                .field(FieldDef.of("currency_unit_label", FieldType.CHAR).label("Unit Label").build())
                .field(FieldDef.of("currency_subunit_label", FieldType.CHAR).label("Subunit Label").build())
                .build();
    }

    private static ModelDef currencyRate() {
        return ModelDef.define("base", RES_CURRENCY_RATE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.DATE).label("Name").required(true).build())
                .field(FieldDef.of("rate", FieldType.FLOAT).label("Rate").build())
                .field(FieldDef.of("company_rate", FieldType.FLOAT).label("Company Rate").build())
                .field(FieldDef.of("inverse_company_rate", FieldType.FLOAT).label("Inverse Company Rate").build())
                .field(FieldDef.of("currency_id", FieldType.MANY2ONE).label("Currency")
                        .comodel(RES_CURRENCY).required(true).ondelete("cascade").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE).label("Company")
                        .comodel(RES_COMPANY).ondelete("cascade").build())
                .build();
    }

    private static ModelDef lang() {
        return ModelDef.define("base", RES_LANG)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).label("Code").required(true).build())
                .field(FieldDef.of("iso_code", FieldType.CHAR).label("ISO Code").build())
                .field(FieldDef.of("url_code", FieldType.CHAR).label("URL Code").required(true).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(false).build())
                .field(FieldDef.of("direction", FieldType.SELECTION).label("Direction")
                        .selection("ltr", "rtl").required(true).defaultValue("ltr").build())
                .field(FieldDef.of("date_format", FieldType.SELECTION).label("Date Format")
                        .selection("%m/%d/%Y", "%d/%m/%Y", "%Y-%m-%d")
                        .required(true).defaultValue("%m/%d/%Y").build())
                .field(FieldDef.of("time_format", FieldType.SELECTION).label("Time Format")
                        .selection("%H:%M:%S", "%I:%M:%S %p")
                        .required(true).defaultValue("%H:%M:%S").build())
                .field(FieldDef.of("week_start", FieldType.SELECTION).label("Week Start")
                        .selection("1", "2", "3", "4", "5", "6", "7").defaultValue("7").build())
                .field(FieldDef.of("grouping", FieldType.SELECTION).label("Grouping")
                        .selection("[]", "[3]", "[3,2]").defaultValue("[3]").build())
                .field(FieldDef.of("decimal_point", FieldType.CHAR).label("Decimal Separator").required(true)
                        .defaultValue(".").build())
                .field(FieldDef.of("thousands_sep", FieldType.CHAR).label("Thousands Separator").defaultValue(",").build())
                .field(FieldDef.of("flag_image", FieldType.IMAGE).label("Flag Image").build())
                .field(FieldDef.of("flag_image_url", FieldType.CHAR).label("Flag Image URL").build())
                .build();
    }

    // ---------- devices, configuration and password wizards ----------

    private static ModelDef deviceLog() {
        return ModelDef.define("base", RES_DEVICE_LOG)
                .recName("session_identifier")
                .field(FieldDef.of("session_identifier", FieldType.CHAR).label("Session Identifier").required(true).build())
                .field(FieldDef.of("platform", FieldType.CHAR).label("Platform").build())
                .field(FieldDef.of("browser", FieldType.CHAR).label("Browser").build())
                .field(FieldDef.of("ip_address", FieldType.CHAR).label("IP Address").build())
                .field(FieldDef.of("country", FieldType.CHAR).label("Country").build())
                .field(FieldDef.of("city", FieldType.CHAR).label("City").build())
                .field(FieldDef.of("device_type", FieldType.SELECTION).label("Device Type")
                        .selection("computer", "mobile").build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE).label("User")
                        .comodel(RES_USERS).ondelete("set_null").build())
                .field(FieldDef.of("first_activity", FieldType.DATETIME).label("First Activity").build())
                .field(FieldDef.of("last_activity", FieldType.DATETIME).label("Last Activity").build())
                .field(FieldDef.of("revoked", FieldType.BOOLEAN).label("Revoked").defaultValue(false).build())
                .build();
    }

    private static ModelDef device() {
        return ModelDef.define("base", RES_DEVICE)
                .inherit(RES_DEVICE_LOG)
                .recName("session_identifier")
                .build();
    }

    private static ModelDef config() {
        return ModelDef.define("base", RES_CONFIG)
                .field(FieldDef.of("name", FieldType.CHAR).label("Name").build())
                .field(FieldDef.of("state", FieldType.SELECTION).label("Status")
                        .selection("init", "done").defaultValue("init").build())
                .build();
    }

    private static ModelDef configSettings() {
        return ModelDef.define("base", RES_CONFIG_SETTINGS)
                .field(FieldDef.of("company_id", FieldType.MANY2ONE).label("Company").comodel(RES_COMPANY).build())
                .field(FieldDef.of("currency_id", FieldType.MANY2ONE).label("Currency").comodel(RES_CURRENCY).build())
                .field(FieldDef.of("lang", FieldType.CHAR).label("Language").build())
                .field(FieldDef.of("tz", FieldType.CHAR).label("Time Zone").build())
                .build();
    }

    private static ModelDef changePasswordWizard() {
        return ModelDef.define("base", CHANGE_PASSWORD_WIZARD)
                .field(FieldDef.of("user_ids", FieldType.ONE2MANY).label("Users")
                        .comodel(CHANGE_PASSWORD_USER).inverse("wizard_id").build())
                .build();
    }

    private static ModelDef changePasswordUser() {
        return ModelDef.define("base", CHANGE_PASSWORD_USER)
                .field(FieldDef.of("wizard_id", FieldType.MANY2ONE).label("Wizard")
                        .comodel(CHANGE_PASSWORD_WIZARD).required(true).ondelete("cascade").build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE).label("User")
                        .comodel(RES_USERS).required(true).ondelete("cascade").build())
                .field(FieldDef.of("user_login", FieldType.CHAR).label("User Login").build())
                .field(FieldDef.of("new_passwd", FieldType.CHAR).label("New Password").defaultValue("").build())
                .build();
    }

    private static ModelDef changePasswordOwn() {
        return ModelDef.define("base", CHANGE_PASSWORD_OWN)
                .field(FieldDef.of("new_password", FieldType.CHAR).label("New Password").build())
                .field(FieldDef.of("confirm_password", FieldType.CHAR).label("Confirm Password").build())
                .build();
    }

    private static String[] langs() { return List.of("en_US", "zh_CN", "fr_FR", "de_DE", "es_ES").toArray(String[]::new); }

    /** Convenience for callers needing an Env-bound model name check. */
    public static boolean hasModel(Env env, String name) {
        return isResModel(name) && env.reg.model(name) != null;
    }

    /** Convenience accessor for base address format of a country record. */
    public static String addressFormat(Env env, int countryId) {
        Object fmt = env.read(RES_COUNTRY, countryId, "address_format");
        return fmt == null || String.valueOf(fmt).isBlank()
                ? ADDRESS_FORMAT : String.valueOf(fmt);
    }

    /** Returns ids of the partner's bank accounts. */
    public static List<Integer> bankIds(Env env, int partnerId) {
        Object v = env.read(RES_PARTNER, partnerId, "bank_ids");
        return v instanceof List<?> l ? jodoo.core.expr.Values.idsOf(l) : List.of();
    }

    /** Returns model,name pairs for all res.* declarations. */
    public static List<Map<String, Object>> summary() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String name : names()) out.add(Map.of("model", name));
        return out;
    }
}
