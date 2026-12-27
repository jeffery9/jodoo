Contacts Addon
==============

Directory UI addon for jodoo over the built-in ``res.*`` models: it ships
views, window actions, menus and dedicated browser components for partners and
their tags, industries, bank accounts, banks, countries, country states,
country groups, companies and users. The addon declares no models or access
rules of its own.

Layout
------

The package follows the Odoo addon physical layout, with compiled Java in place
of Python modules:

.. code-block:: text

   addons/contacts/
   ├── manifest.toml                        Addon descriptor
   ├── README.rst                           This document
   ├── DESCRIPTION.rst                      Application description
   ├── views/contacts_views.xml             Views, actions and menus for res.partner and related models
   ├── static/src/
   │   ├── js/contacts.js                   Partner board and directory components
   │   └── css/contacts.css                 Dedicated offline styles
   └── tests/
       ├── features/contacts_directory.feature   Addon-owned Gherkin specification
       ├── java/jodoo/addons/contacts/ContactsBddTest.java
       └── js/contacts.test.js              Executable component tests

Contributions
-------------

The addon depends on ``base`` and ``web`` and is not auto-installed
(``auto_install = false``). Installing it publishes primary list, form, search
and kanban views for ``res.partner`` plus list, form and search views for the
related partner models, window actions and a nested ``lucide:users`` Contacts
menu; the partner kanban view selects the ``contacts_partner_board`` renderer
and groups by ``company_type``. Uninstalling withdraws the views, actions,
menus and assets while the underlying ``res.*`` models stay available.

Directory UI
------------

``static/src/js/contacts.js`` registers:

* ``contacts_partner_board`` as a ``js_class`` kanban renderer for
  ``res.partner`` that decorates arch-driven cards with company type, address
  type, company flag, industry, city and country badges formatted from server
  field metadata;
* ``contacts.directory`` as a client action component showing model counts for
  ``res.partner``, ``res.partner.category``, ``res.partner.industry``,
  ``res.partner.bank``, ``res.bank``, ``res.country``, ``res.country.state``,
  ``res.country.group``, ``res.company`` and ``res.users``, recent partner
  cards, partner tags and industries, with links to each model's views and
  records.

All rendered values are HTML-escaped; unknown model names are ignored and
never opened.
