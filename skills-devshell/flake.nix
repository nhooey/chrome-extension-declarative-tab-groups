{
  description = "chrome-extension-declarative-tab-groups dev-shell skill set: an isolated sub-flake invoked at runtime by the root devShell, never a root input, so the skill sources live only in this flake's lock.";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    systems.url = "github:nix-systems/default";

    # The builder lib; it carries no skill inputs.
    agent-skills-nix = {
      url = "github:nhooey/agent-skills-nix";
      inputs.nixpkgs.follows = "nixpkgs";
    };

    # Skill sources, the same repos `github:nhooey/agent-skills-nixpkgs` aggregates.
    # They follow `nixpkgs` but not `agent-skills-nix`, so each keeps its own
    # compatible builder.
    coding-agent-skills = {
      url = "github:nhooey/coding-agent-skills";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    git-skills = {
      url = "github:nhooey/git-skills";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    shell-skills = {
      url = "github:nhooey/shell-skills";
      inputs.nixpkgs.follows = "nixpkgs";
    };
    software-design-skills = {
      url = "github:nhooey/software-design-skills";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs =
    {
      nixpkgs,
      agent-skills-nix,
      ...
    }@inputs:
    agent-skills-nix.lib.mkDevshellSkillsFlake {
      inherit nixpkgs;
      systems = import inputs.systems;
      name = "chrome-extension-declarative-tab-groups-devshell";
      sources = [
        # Commits, branches and pull requests.
        { source = inputs.git-skills; }
        # Safe shell commands: named deletes, PIDs, no machine-wide changes.
        { source = inputs.shell-skills; }
        # Headless runs in a checkout and a tidy scratchpad.
        {
          source = inputs.coding-agent-skills;
          skills = [
            "coding-agent-headless-in-checkout"
            "coding-agent-scratchpad-scripts"
          ];
        }
        # Plans as a declarative graph.
        {
          source = inputs.software-design-skills;
          skills = [
            "software-design-declarative-plan-graph"
          ];
        }
      ];
    };
}
