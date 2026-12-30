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
        { pkgs, ... }:
        let
          inherit (pkgs) lib;

          # The one Node: the package and its npm dependencies are built with
          # it, and the dev shell and the checks run it.
          nodejs = pkgs.nodejs_26;

          packageJson = lib.importJSON ./package.json;

          # The npm dependencies, each fetched by the integrity hash
          # package-lock.json records, so no hash is kept beside the lock.
          npmLock = {
            package = packageJson;
            packageLock = lib.importJSON ./package-lock.json;
          };

          # The package: its sources under lib/node_modules/, and the rest
          # as scripts/package.ts lays it out from what `npm run build`
          # bundles: the unpacked extension under
          # share/declarative-tab-groups/extension/, the host's manifest
          # under share/declarative-tab-groups/native-messaging-host/, and
          # the programs under lib/declarative-tab-groups/: the command
          # linked from bin/, and the host from libexec/, off the PATH since
          # only Chrome runs it. The fixup phase points their `#!` lines at
          # this flake's Node.
          package = pkgs.buildNpmPackage {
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
        in
        {
          packages = {
            default = package;
            ts = package;
          };
        };
    };
}
