package jodoo.core.ir;

import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.List;

/**
 * R38 indentation-free translation layer for {@code jodoo-brace}.
 *
 * <p>Translates explicit-brace blocks and {@code ;}/newline statement separators
 * into the canonical indentation grammar of {@link ServerActionCode}, so both
 * languages share one AST, one static validator, one set of builtins, one
 * step/loop budget and the same {@link Env}/ACL invariant 22. Whitespace and
 * indentation are irrelevant; unsupported Python syntax is reported with an
 * explicit migration diagnostic.</p>
 */
public final class ServerActionBrace {
    private static final int MAX_TOKENS = 32768;
    private static final int MAX_LINES = 4096;

    private ServerActionBrace() {}

    public static void validate(String code) {
        ServerActionCode.validate(translate(code));
    }

    public static Object execute(Env env, String code, ServerActionContext ctx) throws Exception {
        return ServerActionCode.execute(env, translate(code), ctx);
    }

    /** Canonicalises brace syntax to indentation-based lines for the shared interpreter. */
    public static String translate(String code) {
        if (code == null || code.isBlank())
            throw new IllegalArgumentException("server action code is blank");
        if (code.length() > 128 * 1024)
            throw new IllegalArgumentException("server action code exceeds size limit");
        for (String unsupported : List.of("class ", "import ", "lambda ", "yield ", "async ", "await "))
            if (code.contains(unsupported))
                throw new IllegalArgumentException(
                        "unsupported Odoo Python syntax '" + unsupported.trim()
                                + "'; migrate to jodoo-brace constructs or a compiled Java handler");
        List<String> tokens = lex(code);
        Parser p = new Parser(tokens);
        List<String> lines = new ArrayList<>();
        p.program(lines, 0);
        if (p.has()) throw p.fail("unexpected token: " + p.peek());
        if (lines.isEmpty()) throw new IllegalArgumentException("server action code is blank");
        return String.join("\n", lines) + "\n";
    }

    private static List<String> lex(String code) {
        List<String> out = new ArrayList<>();
        String[] raw = code.split("\\R", -1);
        for (int i = 0; i < raw.length; i++) {
            out.addAll(ServerActionCode.tokenize(raw[i], i + 1));
            out.add("\n");
        }
        if (out.size() > MAX_TOKENS)
            throw new IllegalArgumentException("server action code token limit exceeded");
        return out;
    }

    private static final class Parser {
        final List<String> t;
        int pos;

        Parser(List<String> t) { this.t = t; }

        boolean has() { return pos < t.size(); }
        String peek() { return has() ? t.get(pos) : "EOF"; }
        void skipSeparators() {
            while (has() && ("\n".equals(t.get(pos)) || ";".equals(t.get(pos)))) pos++;
        }
        IllegalArgumentException fail(String msg) {
            return new IllegalArgumentException("server action brace syntax: " + msg);
        }

        void program(List<String> lines, int indent) {
            skipSeparators();
            if (has() && "{".equals(peek())) {
                block(lines, indent);
                skipSeparators();
                return;
            }
            while (has() && !"}".equals(peek())) {
                skipSeparators();
                if (!has() || "}".equals(peek())) break;
                statement(lines, indent);
            }
        }

        void block(List<String> lines, int indent) {
            if (!"{".equals(peek())) throw fail("expected '{' to open a block");
            pos++;
            skipSeparators();
            while (has() && !"}".equals(peek())) {
                skipSeparators();
                if (!has() || "}".equals(peek())) break;
                statement(lines, indent);
            }
            if (!"}".equals(peek())) throw fail("expected '}' to close a block");
            pos++;
        }

        private void statement(List<String> lines, int indent) {
            if (lines.size() >= MAX_LINES) throw fail("statement limit exceeded");
            String head = peek();
            if ("ID:if".equals(head)) {
                ifStatement(lines, indent);
                return;
            }
            if ("ID:for".equals(head) || "ID:while".equals(head)
                    || "ID:def".equals(head) || "ID:try".equals(head)) {
                compound(lines, indent, head);
                return;
            }
            List<String> expr = untilSeparator();
            if (expr.isEmpty()) throw fail("empty statement");
            if (expr.size() == 1 && "ID:pass".equals(expr.get(0))) {
                emit(lines, indent, List.of("ID:pass"));
                return;
            }
            if ("ID:return".equals(expr.get(0))) {
                emit(lines, indent, expr);
                return;
            }
            emit(lines, indent, expr);
        }

        private void ifStatement(List<String> lines, int indent) {
            pos++; // if
            List<String> cond = until("{");
            if (cond.isEmpty()) throw fail("expected condition after 'if'");
            emit(lines, indent, concat(List.of("ID:if"), cond, List.of(":")));
            block(lines, indent + 4);
            skipSeparators();
            while ("ID:elif".equals(peek())) {
                pos++;
                List<String> elifCond = until("{");
                if (elifCond.isEmpty()) throw fail("expected condition after 'elif'");
                emit(lines, indent, concat(List.of("ID:elif"), elifCond, List.of(":")));
                block(lines, indent + 4);
                skipSeparators();
            }
            if ("ID:else".equals(peek())) {
                pos++;
                emit(lines, indent, List.of("ID:else", ":"));
                block(lines, indent + 4);
                skipSeparators();
            }
        }

        private void compound(List<String> lines, int indent, String head) {
            pos++;
            List<String> header = "ID:try".equals(head) ? List.of() : until("{");
            if (!"ID:try".equals(head) && header.isEmpty())
                throw fail("expected header after " + head.substring(3));
            emit(lines, indent, concat(List.of(head), header, List.of(":")));
            block(lines, indent + 4);
            skipSeparators();
            if ("ID:def".equals(head)) return;
            if ("ID:try".equals(head) && "ID:except".equals(peek())) {
                pos++;
                List<String> except = new ArrayList<>();
                while (has() && !"{".equals(peek())) {
                    String tok = t.get(pos++);
                    if (!"\n".equals(tok) && !";".equals(tok)) except.add(tok);
                }
                if (!("{".equals(peek()))) throw fail("expected '{' after 'except'");
                emit(lines, indent, concat(List.of("ID:except"), except, List.of(":")));
                block(lines, indent + 4);
                skipSeparators();
            }
        }

        /** Collects tokens until a top-level '{' delimiter. */
        private List<String> until(String delimiter) {
            List<String> out = new ArrayList<>();
            int depth = 0;
            while (has()) {
                String tok = t.get(pos);
                if (depth == 0 && delimiter.equals(tok)) return out;
                if (depth == 0 && ("\n".equals(tok) || ";".equals(tok))) {
                    pos++;
                    continue;
                }
                pos++;
                if ("(".equals(tok) || "[".equals(tok) || "{".equals(tok)) depth++;
                else if (")".equals(tok) || "]".equals(tok) || "}".equals(tok)) depth--;
                if (depth < 0) throw fail("unbalanced closing bracket");
                out.add(tok);
            }
            throw fail("expected '" + delimiter + "'");
        }

        /** Collects one statement up to a top-level separator or closing brace. */
        private List<String> untilSeparator() {
            List<String> out = new ArrayList<>();
            int depth = 0;
            while (has()) {
                String tok = t.get(pos);
                if (depth == 0 && ("\n".equals(tok) || ";".equals(tok) || "}".equals(tok))) {
                    if ("\n".equals(tok) || ";".equals(tok)) pos++;
                    return out;
                }
                pos++;
                if ("(".equals(tok) || "[".equals(tok) || "{".equals(tok)) depth++;
                else if (")".equals(tok) || "]".equals(tok) || "}".equals(tok)) depth--;
                if (depth < 0) throw fail("unbalanced closing bracket");
                out.add(tok);
            }
            return out;
        }

        private static List<String> concat(List<String> a, List<String> b, List<String> c) {
            List<String> out = new ArrayList<>(a);
            out.addAll(b);
            out.addAll(c);
            return out;
        }

        private static void emit(List<String> lines, int indent, List<String> tokens) {
            if (tokens.isEmpty() || lines.size() >= MAX_LINES)
                throw new IllegalArgumentException("server action brace statement limit exceeded");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < indent; i++) sb.append(' ');
            for (int i = 0; i < tokens.size(); i++) {
                if (i > 0) sb.append(' ');
                String tok = tokens.get(i);
                if (tok.startsWith("ID:")) tok = tok.substring(3);
                else if (tok.startsWith("NUM:")) tok = tok.substring(4);
                else if (tok.startsWith("STR:")) tok = quote(tok.substring(4));
                sb.append(tok);
            }
            lines.add(sb.toString());
        }

        private static String quote(String raw) {
            StringBuilder sb = new StringBuilder("'");
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == '\\') sb.append("\\\\");
                else if (c == '\'') sb.append("\\'");
                else if (c == '\n') sb.append("\\n");
                else if (c == '\r') sb.append("\\r");
                else if (c == '\t') sb.append("\\t");
                else sb.append(c);
            }
            return sb.append('\'').toString();
        }
    }
}
