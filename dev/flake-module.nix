{
  inputs,
  self,
  ...
}:
{
  imports = [
    inputs.devshell.flakeModule
    inputs.treefmt-nix.flakeModule
    inputs.nix-dev-modules.flakeModules.default
  ];

  perSystem =
    {
      lib,
      pkgs,
      system,
      ...
    }:
    let
      # The one Node: the package and its npm dependencies are built with
      # it, and the dev shell and the checks run it.
      nodejs = pkgs.nodejs_26;

      package = self.packages.${system}.default;

      packageJson = lib.importJSON ../package.json;

      # The npm dependencies, each fetched by the integrity hash
      # package-lock.json records, so no hash is kept beside the lock.
      npmLock = {
        package = packageJson;
        packageLock = lib.importJSON ../package-lock.json;
      };

      # The development dependencies as one node_modules, for the checks.
      nodeModules = pkgs.importNpmLock.buildNodeModules (npmLock // { inherit nodejs; });

      # Runs the installed command and host on the flake's Node, and
      # checks the host's manifest with scripts/check-host-manifest.ts.
      programs = pkgs.runCommand "declarative-tab-groups-programs" {
        inherit package;
        nativeBuildInputs = [ nodejs ];
        src = lib.fileset.toSource {
          root = ../.;
          fileset = lib.fileset.unions [
            ../package.json
            ../scripts/check-host-manifest.ts
            ../spec
            ../src
          ];
        };
      } (builtins.readFile ../scripts/check-programs.sh);

      # Runs one of package.json's scripts on the sources, the tests and
      # the files the tests read, with the flake's node_modules.
      npmCheck =
        name: script:
        pkgs.runCommand "declarative-tab-groups-${name}" {
          nativeBuildInputs = [ nodejs ];
          src = lib.fileset.toSource {
            root = ../.;
            fileset = lib.fileset.unions [
              ../package.json
              ../tsconfig.json
              ../tsconfig.base.json
              ../spec
              ../scripts
              ../src
              ../tests
              ../docs/protocol.md
              ../README.md
              ../nix/modules/home-manager/default.nix
            ];
          };
          nodeModules = "${nodeModules}/node_modules";
          inherit script;
        } (builtins.readFile ../scripts/run-npm-script.sh);
    in
    {
      nixDevModules = {
        analysisShell = {
          enable = true;
          name = "declarative-tab-groups-analysis";
          languages = [ "typescript" ];
          extraPackages = [ nodejs ];
        };

        treefmtPresets = {
          enable = true;
          shell = false;
          yaml = true;
          extraPrettierIncludes = [
            "*.css"
            "*.html"
            "*.json"
            "*.ts"
            "*.tsx"
          ];
        };
      };

      treefmt.settings.global.excludes = [
        ".agents/**" # installed third-party skills, not ours to reformat
        ".claude/**"
        "package-lock.json" # npm's output, kept as npm writes it
      ];

      checks = {
        inherit package programs;
        typecheck = npmCheck "typecheck" "typecheck";
        tests = npmCheck "tests" "test";
        home-manager-module = import ../tests/nix/home-manager-module.nix {
          inherit lib pkgs package;
          module = self.homeManagerModules.default;
        };
      };

      devshells.default = {
        name = "chrome-extension-declarative-tab-groups";
        motd = "Entered chrome-extension-declarative-tab-groups (run 'menu' for commands).";
        packages = [ nodejs ];
        commands = [
          # dev
          {
            category = "dev";
            name = "check";
            help = "Run all flake checks";
            command = "nix flake check";
          }
          {
            category = "dev";
            name = "fmt";
            help = "Format the repository";
            command = "nix fmt";
          }
          {
            category = "dev";
            name = "update-flake";
            help = "Update flake inputs";
            command = "nix flake update";
          }
        ];
      };
    };
}
