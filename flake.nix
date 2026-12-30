{
  description = "declarative-tab-groups: a Chrome and Brave extension, native host, CLI, and command console to query and declaratively reconcile windows, tab groups, and tabs without taking focus";

  inputs = {
    # Rolling, for a current Node: the tests run TypeScript straight through
    # `node --test`, which strips the types.
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-parts = {
      url = "github:hercules-ci/flake-parts";
      inputs.nixpkgs-lib.follows = "nixpkgs";
    };
    systems.url = "github:nix-systems/default";
    clj-nix = {
      url = "github:jlesquembre/clj-nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs =
    { flake-parts, ... }@inputs:
    flake-parts.lib.mkFlake { inherit inputs; } {
      systems = import inputs.systems;
      imports = [
        inputs.flake-parts.flakeModules.partitions
      ];

      partitionedAttrs = {
        checks = "dev";
        devShells = "dev";
        formatter = "dev";
      };

      partitions.dev = {
        extraInputsFlake = ./dev;
        module = {
          imports = [ ./dev/flake-module.nix ];
        };
      };

      # `programs.declarative-tab-groups`, for a Home Manager configuration.
      flake.homeManagerModules.default = import ./nix/modules/home-manager/default.nix inputs.self.packages;

      perSystem =
        { pkgs, system, ... }:
        let
          inherit (pkgs) lib;

          # Shared toolchains pinned once across packages, checks, and devShell.
          nodejs = pkgs.nodejs_26;
          pinnedJdk = pkgs.jdk21_headless;
          clojure = pkgs.clojure.override { jdk = pinnedJdk; };
          babashka = pkgs.babashka;
          cljNixPkgs = inputs.clj-nix.packages.${system};

          packageJson = lib.importJSON ./package.json;

          # The npm dependencies, each fetched by the integrity hash
          # package-lock.json records, so no hash is kept beside the lock.
          npmLock = {
            package = packageJson;
            packageLock = lib.importJSON ./package-lock.json;
          };

          nodeModules = pkgs.importNpmLock.buildNodeModules (npmLock // { inherit nodejs; });

          cljCache = cljNixPkgs.mk-deps-cache {
            lockfile = ./deps-lock.json;
          };

          # The TypeScript package: its sources under lib/node_modules/, and
          # the rest as scripts/package.ts lays it out from what `npm run build`
          # bundles: the unpacked extension under
          # share/declarative-tab-groups/extension/, the host's manifest
          # under share/declarative-tab-groups/native-messaging-host/, and
          # the programs under lib/declarative-tab-groups/: the command
          # linked from bin/, and the host from libexec/, off the PATH since
          # only Chrome runs it. The fixup phase points their `#!` lines at
          # this flake's Node.
          tsPackage = pkgs.buildNpmPackage {
            pname = packageJson.name;
            inherit (packageJson) version;
            inherit nodejs;
            src = lib.fileset.toSource {
              root = ./.;
              fileset = lib.fileset.unions [
                ./package.json
                ./package-lock.json
                ./spec
                ./impl/ts
              ];
            };
            npmDeps = pkgs.importNpmLock npmLock;
            inherit (pkgs.importNpmLock) npmConfigHook;
            postInstall = ''
              node impl/ts/scripts/package.ts "$out"
            '';
          };

          # Shared Track 1 unpacked MV3 extension (`manifest.json`,
          # `service-worker.js`, `console.html`, `console.css`, `console.js`),
          # compiled offline via Squint, `shadow-cljs release` (`:esm`
          # `:advanced` against `chrome_externs.js`), and esbuild.
          cljExtension = pkgs.runCommand "${packageJson.name}-clj-extension-${packageJson.version}" {
            nativeBuildInputs = [
              clojure
              nodejs
              pinnedJdk
            ];
            src = lib.fileset.toSource {
              root = ./.;
              fileset = lib.fileset.unions [
                ./deps.edn
                ./package.json
                ./spec
                ./impl/shared/form_check.cljs
                ./impl/clj/externs
                ./impl/clj/scripts/stage_assets.mjs
                ./impl/clj/shadow-cljs.edn
                ./impl/clj/src
              ];
            };
            nodeModules = "${nodeModules}/node_modules";
            inherit cljCache;
          } (builtins.readFile ./impl/clj/scripts/build-extension.sh);

          cljLocalSrc = lib.fileset.toSource {
            root = ./.;
            fileset = lib.fileset.unions [
              ./deps.edn
              ./deps-lock.json
              ./spec
              ./impl/clj/resources
              ./impl/clj/scripts
              ./impl/clj/src
            ];
          };

          # Track 1 Babashka package (`packages.clj`): single-file Babashka
          # multicall uberscript paired with the `shadow-cljs` extension.
          cljPackage = pkgs.runCommand "${packageJson.name}-clj-${packageJson.version}" {
            src = cljLocalSrc;
            bbBin = "${babashka}/bin/bb";
            envBin = "${pkgs.coreutils}/bin/env";
            extensionDir = "${cljExtension}";
            inherit cljCache;
          } (builtins.readFile ./impl/clj/scripts/build-bb-package.sh);

          # Track 1 AOT uberjar and multicall GraalVM `native-image` binary
          # (`packages.clj-native`) paired with the `shadow-cljs` extension.
          cljUberjar = cljNixPkgs.mkCljBin {
            jdkRunner = pinnedJdk;
            projectSrc = cljLocalSrc;
            name = "dtg/declarative-tab-groups";
            inherit (packageJson) version;
            main-ns = "dtg.main";
          };

          cljGraalBin = cljNixPkgs.mkGraalBin {
            cljDrv = cljUberjar;
          };

          cljNativePackage = pkgs.runCommand "${packageJson.name}-clj-native-${packageJson.version}" {
            src = cljLocalSrc;
            bbBin = "${babashka}/bin/bb";
            nativeProgram = "${cljGraalBin}/bin/declarative-tab-groups";
            extensionDir = "${cljExtension}";
            inherit cljCache;
          } (builtins.readFile ./impl/clj/scripts/build-native-package.sh);

          # Track 2 JVM-free Cherry package (`packages.cherry`): MV3 service
          # worker, Squint `form_check`, Reagami + CodeMirror 6 console UI, and
          # Node 26 ES module CLI and native host bundled offline with esbuild.
          cherryPackage = pkgs.buildNpmPackage {
            pname = "${packageJson.name}-cherry";
            inherit (packageJson) version;
            inherit nodejs;
            src = lib.fileset.toSource {
              root = ./.;
              fileset = lib.fileset.unions [
                ./package.json
                ./package-lock.json
                ./spec
                ./impl/shared/form_check.cljs
                ./impl/cherry
              ];
            };
            npmDeps = pkgs.importNpmLock npmLock;
            inherit (pkgs.importNpmLock) npmConfigHook;
            buildPhase = "node impl/cherry/scripts/build.mjs dist";
            installPhase = ''node impl/cherry/scripts/build.mjs --package "$out" dist'';
          };
        in
        {
          packages = {
            default = tsPackage;
            ts = tsPackage;
            clj = cljPackage;
            clj-native = cljNativePackage;
            cherry = cherryPackage;
          };
        };
    };
}
