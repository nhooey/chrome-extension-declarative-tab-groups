# The Home Manager module, the flake's `homeManagerModules.default`. It
# makes the links `declarative-tab-groups install` makes: the native host's
# manifest in Google Chrome's and Brave's native-messaging folders through
# `home.file`, and the unpacked extension in `xdg.dataFile` with
# `recursive = true` so the extension folder is a real directory holding
# per-file symlinks (preventing macOS's NSOpenPanel from resolving a
# directory symlink to an immutable /nix/store path). A function of the
# flake's `packages`, so `package` defaults to this flake's for the system.
packages:
{
  config,
  lib,
  pkgs,
  ...
}:
let
  cfg = config.programs.declarative-tab-groups;
  layout = lib.importJSON ../../../src/command/layout.json;
  identity = lib.importJSON ../../../src/extension/identity.json;
  manifestFile = "${identity.nativeHostName}.json";
  manifestSource = "${cfg.package}/${layout.package.hostManifests}/${manifestFile}";
in
{
  options.programs.declarative-tab-groups = {
    enable = lib.mkEnableOption "declarative-tab-groups, which sets a named Google Chrome or Brave tab group's exact tabs from any local program";

    package = lib.mkOption {
      type = lib.types.package;
      default = packages.${pkgs.stdenv.hostPlatform.system}.default;
      defaultText = lib.literalExpression "declarative-tab-groups.packages.\${pkgs.stdenv.hostPlatform.system}.default";
      description = "The declarative-tab-groups package.";
    };
  };

  config = lib.mkIf cfg.enable {
    assertions = [
      {
        assertion = pkgs.stdenv.hostPlatform.isDarwin;
        message = "programs.declarative-tab-groups works only on macOS, where Google Chrome and Brave read native-messaging hosts from ~/${layout.home.hostManifests.chrome} and ~/${layout.home.hostManifests.brave}.";
      }
    ];

    home.packages = [ cfg.package ];

    home.file = {
      "${layout.home.hostManifests.chrome}/${manifestFile}".source = manifestSource;
      "${layout.home.hostManifests.brave}/${manifestFile}".source = manifestSource;
    };

    xdg.dataFile."${layout.home.extension}" = {
      source = "${cfg.package}/${layout.package.extension}";
      recursive = true;
    };
  };
}
