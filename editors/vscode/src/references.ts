// Decode only literal labels and identifiers. Scope and shadowing stay with
// the language server, which points us at an import's declaration.
type Token = { value: string; start: number; top: boolean; string: boolean; closed: boolean };

function* tokens(text: string): Generator<Token> {
    let depth = 0, top = true;
    const word = /[a-zA-Z_][a-zA-Z_0-9]*/y;
    for (let i = text.startsWith("\uFEFF") ? 1 : 0; i < text.length;) {
        const c = text[i];
        if (c === "\r" || c === "\n") {
            top = depth === 0;
            i++;
        } else if (c === "#") {
            while (i < text.length && text[i] !== "\r" && text[i] !== "\n") i++;
        } else if (c === "\\" && /[\r\n]/.test(text[i + 1])) {
            i += text.startsWith("\r\n", i + 1) ? 3 : 2;
        } else if (/\s/.test(c)) {
            top = false;
            i++;
        } else if (c === '"' || c === "'" || (c === "r" && (text[i + 1] === '"' || text[i + 1] === "'"))) {
            if (c === "r") i++;
            const triple = text[i].repeat(3);
            const delimiter = text.startsWith(triple, i) ? triple : text[i];
            i += delimiter.length;
            const start = i;
            while (i < text.length && !text.startsWith(delimiter, i)) {
                if (delimiter.length === 1 && (text[i] === "\r" || text[i] === "\n")) break;
                if (text[i] === "\\") i += text.startsWith("\r\n", i + 1) ? 2 : 1;
                i++;
            }
            const closed = text.startsWith(delimiter, i);
            yield { value: text.slice(start, i), start, top, string: true, closed };
            if (!closed) return;
            i += delimiter.length;
            top = false;
        } else {
            word.lastIndex = i;
            const value = word.exec(text)?.[0] ?? c;
            yield { value, start: i, top, string: false, closed: true };
            if ("([{".includes(c)) depth++;
            if (")]}".includes(c)) depth--;
            i += value.length;
            top = false;
        }
    }
}

function contains(token: Token, at: number) {
    return at >= token.start && at <= token.start + token.value.length;
}

function loadAt(load: Token[], at: number) {
    const path = load[2];
    if (load[1]?.value !== "(" || !path?.string || load[3]?.value !== ",") return;
    if (contains(path, at)) return { label: path.value };
    for (let i = 4; i < load.length - 1;) {
        const local = load[i];
        if (!local.string) {
            if (!/^[a-zA-Z_]\w*$/.test(local.value) || load[i + 1]?.value !== "=") return;
            i += 2;
        }
        const symbol = load[i++];
        if (!symbol?.string || !/^[a-zA-Z_]\w*$/.test(symbol.value) ||
            (i !== load.length - 1 && load[i++]?.value !== ",")) return;
        if (contains(local, at) || contains(symbol, at)) return { label: path.value, symbol: symbol.value };
    }
}

export function referenceAt(text: string, at: number): { label: string; symbol?: string } | undefined {
    let load: Token[] | undefined;
    for (const token of tokens(text)) {
        if (token.top) load = !token.string && token.value === "load" ? [] : undefined;
        if (load) {
            if (load.length >= 4096) return;
            load.push(token);
            if (!token.string && token.value === ")") {
                if (token.start >= at) return loadAt(load, at);
                load = undefined;
            }
        } else {
            if (token.start > at) return;
            if (token.string && token.closed && contains(token, at)) return { label: token.value };
        }
    }
}

export function literalAt(text: string, at: number) {
    for (const token of tokens(text)) {
        if (token.start > at) return;
        if (token.string && contains(token, at)) return token;
    }
}

export function declaration(text: string, name: string) {
    let before: Token | undefined, previous: Token | undefined;
    for (const token of tokens(text)) {
        if (!token.top && !token.string && previous && !previous.string && previous.value === name &&
            ((previous.top && token.value === "=" && text[token.start + 1] !== "=") ||
            (before?.top && !before.string && before.value === "def" && token.value === "("))) {
            const lines = text.slice(0, previous.start).split(/\r\n?|\n/);
            return { line: lines.length - 1, character: lines.at(-1)!.length };
        }
        before = previous;
        previous = token;
    }
}
