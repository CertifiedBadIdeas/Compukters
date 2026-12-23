# All-addon development stand

This independent Gradle build runs the main mod, five integration modules and the pinned Aeronautics/Sable/Propulsion/Cosmonautics
runtime together in ordinary client/server runs. GameTests retain the original physics runtime without Cosmonautics,
which requires its Deep Space dimension. It produces no distributable umbrella mod.

The [canonical Wiki guide](https://certifiedbadideas.github.io/Compukters/DEV-STAND/) owns setup commands, runtime
versions, temporary chunk-loading controls and lifecycle verification details.

The optional stand uses the sibling `Compukters-Addons` checkout. For another location pass
`-PaddonsCheckout=/absolute/path/to/Compukters-Addons` to the stand build.
Start an interactive client from the repository root with these commands.

```sh
git submodule update --init host/compukter-vm
# Once, if the sibling checkout is missing
git clone https://github.com/CertifiedBadIdeas/Compukters-Addons.git ../Compukters-Addons
./gradlew stageAddonDevelopmentDependencies
cd addons/dev
./gradlew runClient
```

For checkout setup and verification policy, start with the
[contributor guides](https://certifiedbadideas.github.io/Compukters/CONTRIBUTORS/).
