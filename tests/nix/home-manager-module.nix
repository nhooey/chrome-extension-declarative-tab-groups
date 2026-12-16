# The flake's `home-manager-module` check: evaluates the Home Manager module
# without Home Manager, against stand-ins for the options it sets, and
# builds an empty output only when, enabled, it yields exactly the package,
# the native-messaging manifest links, and the recursive xdg.dataFile
# extension directory, and, disabled, nothing.
{
  lib,
  pkgs,
  module,
  package,
}:
let
  identity = lib.importJSON ../../src/extension/identity.json;
  manifestFile = "${identity.nativeHostName}.json";

  # Home Manager's options, as far as the module sets them.
  stubs = {
    options = {
      assertions = lib.mkOption {
        type = lib.types.listOf lib.types.unspecified;
        default = [ ];
      };
      home.packages = lib.mkOption {
        type = lib.types.listOf lib.types.package;
        default = [ ];
      };
      home.file = lib.mkOption {
        type = lib.types.attrsOf (
          lib.types.submodule {
            options.source = lib.mkOption { type = lib.types.path; };
          }
        );
        default = { };
      };
      xdg.dataFile = lib.mkOption {
        type = lib.types.attrsOf (
          lib.types.submodule {
            options = {
              source = lib.mkOption { type = lib.types.path; };
              recursive = lib.mkOption {
                type = lib.types.bool;
                default = false;
              };
            };
          }
        );
        default = { };
      };
    };
  };

  evaluate =
    settings:
    (lib.evalModules {
      modules = [
        stubs
        module
        settings
        { _module.args.pkgs = pkgs; }
      ];
    }).config;

  enabled = evaluate { programs.declarative-tab-groups.enable = true; };
  disabled = evaluate { };

  sources = config: lib.mapAttrs (_: file: toString file.source) config.home.file;
  dataFiles =
    config:
    lib.mapAttrs (_: file: {
      source = toString file.source;
      inherit (file) recursive;
    }) config.xdg.dataFile;
  outPaths = map (p: p.outPath);

  failures =
    lib.optional (
      sources enabled != {
        "Library/Application Support/Google/Chrome/NativeMessagingHosts/${manifestFile}" =
          "${package}/share/declarative-tab-groups/native-messaging-host/${manifestFile}";
        "Library/Application Support/BraveSoftware/Brave-Browser/NativeMessagingHosts/${manifestFile}" =
          "${package}/share/declarative-tab-groups/native-messaging-host/${manifestFile}";
      }
    ) "enabled, the module links ${builtins.toJSON (sources enabled)}"
    ++ lib.optional (
      dataFiles enabled != {
        "declarative-tab-groups/extension" = {
          source = "${package}/share/declarative-tab-groups/extension";
          recursive = true;
        };
      }
    ) "enabled, the module sets xdg.dataFile ${builtins.toJSON (dataFiles enabled)}"
    ++ lib.optional (
      outPaths enabled.home.packages != [ package.outPath ]
    ) "enabled, the module installs ${toString (outPaths enabled.home.packages)}"
    ++ lib.optional (
      map (a: a.assertion) enabled.assertions != [ pkgs.stdenv.hostPlatform.isDarwin ]
    ) "enabled, the module asserts macOS ${builtins.toJSON enabled.assertions}"
    ++ lib.optional (
      disabled.home.file != { }
      || disabled.xdg.dataFile != { }
      || disabled.home.packages != [ ]
      || disabled.assertions != [ ]
    ) "disabled, the module sets something";
in
if failures == [ ] then
  pkgs.runCommand "declarative-tab-groups-home-manager-module" { } "touch $out"
else
  throw "the Home Manager module: ${lib.concatStringsSep "; " failures}"
