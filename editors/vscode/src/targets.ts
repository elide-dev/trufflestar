// BUILD files can also call macros. A literal name is a candidate, never a claim
// that loading the package would actually create that target.
type Target = { name: string; rule: string; line: number; character: number; test: boolean };

const notRules = new Set([
    "load", "package", "exports_files", "licenses", "distribs", "glob", "select",
    "package_name", "repository_name", "module_name", "module_version", "existing_rule",
    "existing_rules", "struct", "dict", "list", "depset", "rule", "aspect", "provider",
    "fail", "print", "def", "if", "elif", "else", "for", "lambda", "return", "while",
    "workspace", "module", "repository_rule", "visibility", "len", "str", "range", "tuple"
]);
const identifier = /^[A-Za-z_][A-Za-z0-9_]*$/;

function call(tokens: string[], line: number, character: number): Target | undefined {
    const qualified = tokens[0] === "native" && tokens[1] === ".";
    const head = qualified ? 2 : 0;
    const rule = tokens[head];
    if (!rule || !identifier.test(rule) || notRules.has(rule) || tokens[head + 1] !== "(" ||
        tokens.indexOf(")") !== tokens.length - 1) return;

    // Nested groups are opaque tokens. Only commas in this argument list remain.
    let name: string | undefined;
    const keys = new Set<string>();
    for (let i = head + 2; i < tokens.length - 1;) {
        const key = tokens[i++];
        if (!identifier.test(key) || keys.has(key) || tokens[i++] !== "=") return;
        keys.add(key);
        const start = i;
        while (i < tokens.length - 1 && tokens[i] !== ",") {
            // A second assignment usually means a missing comma. Allow comparison operators.
            if (tokens[i] === ";" || (tokens[i] === "=" && tokens[i + 1] !== "=" &&
                !["=", "!", "<", ">"].includes(tokens[i - 1]))) return;
            i++;
        }
        if (i === start || tokens[start] === "=" || tokens[i - 1] === "=") return;
        if (key === "name") {
            if (i !== start + 1) return;
            // The scanner normalizes string delimiters but never decodes escapes.
            const value = tokens[start];
            if (!value.startsWith('"')) return;
            name = value.slice(1);
            // Keep the generated label local and never turn a lens into a target pattern.
            if (!/^[A-Za-z0-9_.+/-]+$/.test(name) || name === "all" || name === "all-targets" ||
                name.split("/").some(part => !part || part === "." || part === ".." || part === "...")) return;
        }
        i++;
    }
    if (!name) return;
    return { name, rule: qualified ? "native." + rule : rule, line, character,
        test: rule.endsWith("_test") || rule === "test_suite" };
}

/** Scan logical top-level statements without evaluating code, reading imports or starting Bazel. */
export function targets(text: string): Target[] {
    const result: Target[] = [];
    const closers: string[] = [];
    const tokens: string[] = [];
    const word = /[A-Za-z_][A-Za-z0-9_]*/y;
    let i = text.startsWith("\uFEFF") ? 1 : 0;
    let line = 0, lineStart = 0, startLine = 0, character = 0;
    let skip = false;

    function newline() {
        if (text[i++] === "\r" && text[i] === "\n") i++;
        line++;
        lineStart = i;
    }

    function finish() {
        if (!skip && tokens.length) {
            const target = call(tokens, startLine, character);
            if (target) result.push(target);
        }
        tokens.length = 0;
    }

    while (i < text.length) {
        const c = text[i];
        if (c === " " || c === "\t" || c === "\f") {
            if (i === lineStart && !tokens.length) skip = true;
            i++;
        } else if (c === "#") {
            while (i < text.length && text[i] !== "\r" && text[i] !== "\n") i++;
        } else if (c === "\r" || c === "\n") {
            if (!closers.length) {
                finish();
                skip = false;
            }
            newline();
        } else if (c === "\\" && (text[i + 1] === "\r" || text[i + 1] === "\n")) {
            i++;
            newline();
        } else if (c === ";" && !closers.length) {
            if (tokens[0] === "def" || tokens[0] === "if" || tokens[0] === "for") skip = true;
            finish();
            i++;
        } else {
            if (!tokens.length) {
                startLine = line;
                character = i - lineStart; // JS indices and VS Code columns both count UTF-16 units.
            }
            if (c === "(" || c === "[" || c === "{") {
                if (closers.length < 2) tokens.push(closers.length ? "()" : c);
                closers.push(c === "(" ? ")" : c === "[" ? "]" : "}");
                i++;
            } else if (c === ")" || c === "]" || c === "}") {
                if (closers.pop() !== c) return result;
                if (!closers.length) tokens.push(c);
                i++;
            } else if (c === '"' || c === "'" || (c === "r" && (text[i + 1] === '"' || text[i + 1] === "'"))) {
                if (c === "r") i++;
                const quote = text[i];
                const delimiter = text.startsWith(quote.repeat(3), i) ? quote.repeat(3) : quote;
                i += delimiter.length;
                const start = i;
                while (i < text.length && !text.startsWith(delimiter, i)) {
                    const escape = text[i] === "\\";
                    if (escape) i++;
                    if (text[i] === "\n" || text[i] === "\r") {
                        if (!escape && delimiter.length === 1) return result;
                        newline();
                    } else i++;
                }
                if (i >= text.length) return result;
                if (closers.length < 2) tokens.push('"' + text.slice(start, i));
                i += delimiter.length;
            } else {
                word.lastIndex = i;
                const token = word.exec(text)?.[0] ?? c;
                if (closers.length < 2) tokens.push(token);
                i += token.length;
            }
        }
    }
    if (!closers.length) finish();
    return result;
}
