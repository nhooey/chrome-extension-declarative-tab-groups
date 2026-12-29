// CodeMirror 6 JSON editor using `codemirror`'s `basicSetup`, `@codemirror/lang-json`,
// `@codemirror/lint` (running live protocol 2 `validateRequest`), `@codemirror/theme-one-dark`
// following `prefers-color-scheme: dark`, and `Mod-Enter` execution.

import { json, jsonParseLinter } from "@codemirror/lang-json";
import { type Diagnostic, linter, lintGutter } from "@codemirror/lint";
import { Compartment, EditorState, Prec } from "@codemirror/state";
import { oneDark } from "@codemirror/theme-one-dark";
import { EditorView, keymap } from "@codemirror/view";
import { basicSetup } from "codemirror";
import { useEffect, useRef } from "preact/hooks";

import { type Request, validateRequest } from "../protocol/index.ts";

export type DraftValidation =
  | { readonly ok: true; readonly request: Request }
  | { readonly ok: false; readonly message: string };

/** Parses and validates raw JSON editor text against protocol `2`. */
export const validateDraftText = (text: string): DraftValidation => {
  if (text.trim() === "") {
    return { ok: false, message: "Enter a protocol 2 JSON request." };
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    return { ok: false, message: `Invalid JSON: ${message}` };
  }
  const checked = validateRequest(parsed);
  if (!checked.ok) {
    return {
      ok: false,
      message: `${checked.error.error.code}: ${checked.error.error.message}`,
    };
  }
  return { ok: true, request: checked.value };
};

const jsonSyntaxLinter = jsonParseLinter();

const protocolLinter = linter((view): readonly Diagnostic[] => {
  const syntaxDiagnostics = jsonSyntaxLinter(view);
  if (syntaxDiagnostics.length > 0) {
    return syntaxDiagnostics;
  }
  const text = view.state.doc.toString();
  const checked = validateDraftText(text);
  return checked.ok
    ? []
    : [
        {
          from: 0,
          to: text.length,
          severity: "error",
          message: checked.message,
        },
      ];
});

export type JsonEditorProps = {
  readonly value: string;
  readonly onChange: (next: string) => void;
  readonly onExecute: () => void;
};

export const JsonEditor = ({ value, onChange, onExecute }: JsonEditorProps) => {
  const hostRef = useRef<HTMLDivElement | null>(null);
  const viewRef = useRef<EditorView | null>(null);
  const onChangeRef = useRef(onChange);
  const onExecuteRef = useRef(onExecute);

  onChangeRef.current = onChange;
  onExecuteRef.current = onExecute;

  useEffect(() => {
    const host = hostRef.current;
    if (host === null) {
      return undefined;
    }

    const themeCompartment = new Compartment();
    const darkMedia = window.matchMedia("(prefers-color-scheme: dark)");
    const executeKeymap = Prec.highest(
      keymap.of([
        {
          key: "Mod-Enter",
          run: () => {
            onExecuteRef.current();
            return true;
          },
        },
      ]),
    );

    const state = EditorState.create({
      doc: value,
      extensions: [
        basicSetup,
        json(),
        lintGutter(),
        protocolLinter,
        themeCompartment.of(darkMedia.matches ? oneDark : []),
        executeKeymap,
        EditorView.updateListener.of((update) => {
          if (update.docChanged) {
            onChangeRef.current(update.state.doc.toString());
          }
        }),
      ],
    });

    const editor = new EditorView({ state, parent: host });
    viewRef.current = editor;

    const onThemeChange = (event: MediaQueryListEvent): void => {
      editor.dispatch({
        effects: themeCompartment.reconfigure(event.matches ? oneDark : []),
      });
    };
    darkMedia.addEventListener("change", onThemeChange);

    return () => {
      darkMedia.removeEventListener("change", onThemeChange);
      editor.destroy();
      viewRef.current = null;
    };
  }, []);

  useEffect(() => {
    const editor = viewRef.current;
    if (editor === null) {
      return;
    }
    const current = editor.state.doc.toString();
    if (current !== value) {
      editor.dispatch({
        changes: { from: 0, to: current.length, insert: value },
      });
    }
  }, [value]);

  return <div ref={hostRef} />;
};
