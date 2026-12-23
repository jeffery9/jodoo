To-Do
=====

Personal and team task board addon for jodoo.

Layout
------

The package follows the Odoo addon physical layout, with compiled Java in place
of Python modules:

.. code-block:: text

   addons/todo/
   ├── manifest.toml                  Addon descriptor
   ├── README.rst                     This document
   ├── DESCRIPTION.rst                Application description
   ├── icons/icon.png                 Application icon
   ├── models/TodoModels.java         Models, fields and method layers
   ├── controllers/TodoControllers.java  HTTP controller routes
   ├── views/todo_views.xml           Views, actions and menus
   ├── data/todo_demo.xml             Demonstration records (not auto-loaded)
   ├── security/ir.model.access.csv   Model access declarations
   ├── security/todo_security.xml     Record rule declarations
   ├── i18n/todo.pot                  Translation template
   └── static/
       ├── description/index.html     Customer-facing description page
       └── src/{css,js}/              Browser assets

Installation
------------

The addon is discovered from the classpath ``/addons/`` directory and installed
through ``ModuleManager``. ``auto_install = true`` enables it together with its
``web`` dependency. Java sources under ``models/`` and ``controllers/`` are
compiled by ``run-tests.sh``, ``run-server.sh`` and ``docker/Dockerfile``.

Security declarations in ``security/`` are parsed from their standard locations;
authorization continues to be enforced by the runtime access-control service
from ``ir.model.access`` and ``ir.rule`` data rows. Demo records are kept
separately and are not loaded during a standard installation.
