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
      # Shared toolchains pinned once across checks, analysis, and devShell.
      nodejs = pkgs.nodejs_26;
      pinnedJdk = pkgs.jdk21_headless;
      clojure = pkgs.clojure.override { jdk = pinnedJdk; };
      babashka = pkgs.babashka;
      depsLockPkg = inputs.clj-nix.packages.${system}.deps-lock;
      cljCache = inputs.clj-nix.packages.${system}.mk-deps-cache {
        lockfile = ../deps-lock.json;
      };

      package = self.packages.${system}.default;
      cljPackage = self.packages.${system}.clj;
      cljNativePackage = self.packages.${system}.clj-native;
      cherryPackage = self.packages.${system}.cherry;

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
      # checks the host's manifest with impl/ts/scripts/check-host-manifest.ts.
      programs = pkgs.runCommand "declarative-tab-groups-programs" {
        inherit package;
        nativeBuildInputs = [ nodejs ];
        src = lib.fileset.toSource {
          root = ../.;
          fileset = lib.fileset.unions [
            ../package.json
            ../spec
            ../impl/ts/scripts/check-host-manifest.ts
            ../impl/ts/src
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
              ../spec
              ../impl/ts
              ../docs/protocol.md
              ../README.md
              ../nix/modules/home-manager/default.nix
            ];
          };
          nodeModules = "${nodeModules}/node_modules";
          inherit script;
        } (builtins.readFile ../scripts/run-npm-script.sh);

      # Static clj-kondo lint and custom never-focus / CHROME_EDGES hook tests.
      kondo = pkgs.runCommand "declarative-tab-groups-kondo" {
        nativeBuildInputs = [
          babashka
          pkgs.clj-kondo
        ];
        src = lib.fileset.toSource {
          root = ../.;
          fileset = lib.fileset.unions [
            ../deps.edn
            ../bb.edn
            ../.clj-kondo
            ../conformance
            ../impl/shared
            ../impl/clj
            ../impl/cherry
          ];
        };
      } ''bb --config /dev/null -cp "$src/impl/clj/test" -m dtg.never-focus-test "$src" && touch "$out"'';

      defaultEvalTracks = [
        "ts=node impl/ts/scripts/eval-core.ts"
        "clj=bb --config /dev/null -cp @CLJ_EVAL_CP@ -m dtg.eval-core"
        "cherry=node impl/cherry/scripts/eval-core.mjs"
      ];

      # Reusable offline Babashka conformance check for any track package.
      mkConformanceCheck =
        {
          name,
          pkg,
          hostTestCmd,
          evalTracks,
        }:
        pkgs.runCommand "declarative-tab-groups-conformance-${name}" {
          nativeBuildInputs = [
            babashka
            nodejs
            pinnedJdk
            pkgs.coreutils
          ];
          src = lib.fileset.toSource {
            root = ../.;
            fileset = lib.fileset.unions [
              ../package.json
              ../spec
              ../conformance
              ../impl/shared
              ../impl/ts
              ../impl/clj/resources
              ../impl/clj/src
              ../impl/clj/test
              ../impl/cherry
              ../docs/protocol.md
              ../README.md
            ];
          };
          package = pkg;
          nodeModules = "${nodeModules}/node_modules";
          evalTracks = lib.concatStringsSep "\n" evalTracks;
          inherit cljCache hostTestCmd;
        } (builtins.readFile ../scripts/check-conformance.sh);
    in
    {
      clojureRepl = {
        enable = true;
        clojurePackage = clojure;
        aliases = "-M:dev:test";
        junit = {
          enable = true;
          aliases = "-M:test:kaocha";
          projectName = "declarative-tab-groups";
        };
      };

      nixDevModules = {
        analysisShell = {
          enable = true;
          name = "declarative-tab-groups-analysis";
          languages = [
            "clojure"
            "typescript"
          ];
          extraPackages = [
            nodejs
            clojure
            babashka
          ];
        };

        devFlakeInputShadowing.enable = true;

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

      treefmt = {
        programs.cljfmt.enable = true;
        settings.global.excludes = [
          ".agents/**" # installed third-party skills, not ours to reformat
          ".claude/**"
          "deps-lock.json" # clj-nix output, kept as deps-lock writes it
          "package-lock.json" # npm's output, kept as npm writes it
        ];
      };

      checks = {
        inherit kondo package programs;
        conformance-ts = mkConformanceCheck {
          name = "ts";
          pkg = package;
          hostTestCmd = "node impl/ts/tests/helpers/launch-host.ts";
          evalTracks = defaultEvalTracks;
        };
        conformance-clj = mkConformanceCheck {
          name = "clj";
          pkg = cljPackage;
          hostTestCmd = "bb --config /dev/null -cp @CLJ_TEST_CP@ -m dtg.launch-host";
          evalTracks = defaultEvalTracks;
        };
        conformance-clj-native = mkConformanceCheck {
          name = "clj-native";
          pkg = cljNativePackage;
          hostTestCmd = "${pinnedJdk}/bin/java -cp @CLJ_JVM_TEST_CP@ clojure.main -m dtg.launch-host";
          evalTracks = defaultEvalTracks;
        };
        conformance-cherry = mkConformanceCheck {
          name = "cherry";
          pkg = cherryPackage;
          hostTestCmd = "node impl/cherry/scripts/launch-host.mjs";
          evalTracks = defaultEvalTracks;
        };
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
        packages = [
          nodejs
          pinnedJdk
          babashka
          pkgs.git
          pkgs.jq
          pkgs.tree
          depsLockPkg
        ];
        devshell.startup.link-jdk.text = ''
          ln -sfn ${pinnedJdk} "$PRJ_ROOT/nix-jdk"
        '';
        commands = [
          # build
          {
            category = "build";
            name = "build-cherry";
            help = "Build the Cherry track package";
            command = ''exec "$PRJ_ROOT/scripts/dev/build-track.sh" cherry "$@"'';
          }
          {
            category = "build";
            name = "build-clj";
            help = "Build the Clojure/Babashka track package";
            command = ''exec "$PRJ_ROOT/scripts/dev/build-track.sh" clj "$@"'';
          }
          {
            category = "build";
            name = "build-clj-native";
            help = "Build the GraalVM native Clojure track package";
            command = ''exec "$PRJ_ROOT/scripts/dev/build-track.sh" clj-native "$@"'';
          }
          {
            category = "build";
            name = "build-ts";
            help = "Build the TypeScript track extension and programs";
            command = ''exec "$PRJ_ROOT/scripts/dev/build-track.sh" ts "$@"'';
          }

          # dev
          {
            category = "dev";
            name = "benchmark";
            help = "Benchmark CLI startup, host RSS, bundle sizes, and eval-core throughput across tracks";
            command = ''exec bb --config /dev/null "$PRJ_ROOT/scripts/dev/benchmark.bb" "$@"'';
          }
          {
            category = "dev";
            name = "check";
            help = "Run all flake checks";
            command = "nix flake check";
          }
          {
            category = "dev";
            name = "conformance";
            help = "Run conformance suite across tracks";
            command = ''exec "$PRJ_ROOT/scripts/dev/conformance.sh" "$@"'';
          }
          {
            category = "dev";
            name = "fmt";
            help = "Format the repository";
            command = "nix fmt";
          }
          {
            category = "dev";
            name = "lint";
            help = "Run TypeScript typecheck and clj-kondo checks";
            command = ''exec "$PRJ_ROOT/scripts/dev/lint.sh" "$@"'';
          }
          {
            category = "dev";
            name = "update-deps";
            help = "Regenerate deps-lock.json and package-lock.json";
            command = ''NIX_STORE_DIR=${builtins.storeDir} exec "$PRJ_ROOT/scripts/dev/update-deps.sh" "$@"'';
          }
          {
            category = "dev";
            name = "update-flake";
            help = "Update flake inputs";
            command = "nix flake update";
          }

          # repl
          {
            category = "repl";
            name = "repl-bb";
            help = "Start worktree-local Babashka nREPL server on 127.0.0.1:0";
            command = ''exec "$PRJ_ROOT/scripts/dev/repl-bb.sh" "$@"'';
          }
          {
            category = "repl";
            name = "repl-cherry";
            help = "Start worktree-local Cherry nREPL server on 127.0.0.1:0";
            command = ''exec "$PRJ_ROOT/scripts/dev/repl-cherry.sh" "$@"'';
          }
          {
            category = "repl";
            name = "repl-cljs";
            help = "Start worktree-local shadow-cljs watch and console harness";
            command = ''exec "$PRJ_ROOT/scripts/dev/repl-cljs.sh" "$@"'';
          }
          {
            category = "repl";
            name = "repl-stop";
            help = "Stop worktree-local REPL servers and remove port files";
            command = ''exec "$PRJ_ROOT/scripts/dev/repl-stop.sh" "$@"'';
          }
        ];
      };
    };
}
