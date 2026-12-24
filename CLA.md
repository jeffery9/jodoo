# Contributor License Agreement

This Contributor License Agreement ("Agreement") applies to all contributions submitted
to the jodoo project ("Project"), licensed under the GNU Affero General Public License,
version 3 (AGPL-3.0). By signing off your commits as described in `CONTRIBUTING.md`,
you ("Contributor") accept this Agreement for each contribution.

## 1. Definitions

"Contribution" means any source code, documentation, tests, data, configuration,
scripts, or other work intentionally submitted to the Project by the Contributor
or on the Contributor's behalf, including any derivative works thereof.

"Submit" means any form of electronic, verbal, or written communication sent to the
Project maintainers or public repositories, including commit messages, pull requests,
and issue attachments, excluding communication conspicuously marked "Not a Contribution".

## 2. Copyright License

The Contributor grants the Project and its recipients a perpetual, worldwide,
non-exclusive, royalty-free, irrevocable copyright license to reproduce, prepare
derivative works of, publicly display, publicly perform, sublicense, and distribute
the Contribution and such derivative works under the terms of the AGPL-3.0 license
(the "License"), including the right to relicense future versions of the Project
under a later version of the AGPL or a license approved by the Project maintainers.

## 3. Patent License

The Contributor grants the Project and its recipients a perpetual, worldwide,
non-exclusive, royalty-free, irrevocable (except as stated below) patent license to
make, have made, use, offer to sell, sell, import, and otherwise transfer the
Contribution, where such license applies only to those patent claims licensable by
the Contributor that are necessarily infringed by the Contribution alone or by
combination of the Contribution with the Project to which it was submitted.

If any entity institutes patent litigation against the Contributor or any other
entity alleging that the Contribution or the Project constitutes direct or
contributory patent infringement, then any patent licenses granted to that entity
under this Agreement terminate as of the date such litigation is filed.

## 4. Representations

The Contributor represents that:

* The Contributor is legally entitled to grant the licenses above.
* Each Contribution is the Contributor's original creation, or the Contributor has
  sufficient rights to submit it under the License.
* If the Contributor is submitting on behalf of an employer, the Contributor has
  the authority to do so and the employer accepts this Agreement.
* The Contribution does not knowingly include code licensed under the GPL/LGPL/AGPL
  that is incompatible with the Project's clean-room and license constraints, nor
  third-party code without clear attribution and a compatible license.

## 5. No Warranty

The Contribution is provided "AS IS", without warranties or conditions of any kind,
express or implied, including without limitation warranties of title, merchantability,
fitness for a particular purpose, or non-infringement.

## 6. How to Sign

Sign each commit with `git commit -s` (or `git commit --signoff`). This appends:

```text
Signed-off-by: Your Name <your.email@example.com>
```

The sign-off certifies that you have read and accept this Agreement and that the
email address matches the author of the commit. The CI `cla` job verifies this
trailer on every commit in a pull request.

The founder and core maintainers listed in `.github/MAINTAINERS` are exempt from
this sign-off requirement because they already hold copyright in the Project;
all other contributors must sign off every commit.
