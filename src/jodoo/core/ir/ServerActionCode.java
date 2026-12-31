package jodoo.core.ir;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-JDK interpreter for Odoo-style {@code ir.actions.server} code blocks.
 *
 * <p>A code block is authored directly in the {@code code} text field and runs
 * statement by statement against the caller's {@link Env}. It supports Python-like
 * indentation, assignments, {@code if}/{@code elif}/{@code else}, {@code for},
 * {@code return}, dict/list literals, and ORM calls through the {@code env},
 * {@code model}, {@code records} and {@code record} bindings. Every ORM call goes
 * through {@code Env}, so generation pinning and three-layer access control apply.
 * There is no Python interpreter, Java compilation, reflection into host classes,
 * or dynamic class generation; step and loop budgets bound execution.</p>
 */
public final class ServerActionCode {
    private static final int MAX_STEPS = 10_000;
    private static final int MAX_LOOP_ITERATIONS = 1_000;
    private static final int MAX_CACHE = 256;
    private static final int MAX_CALL_DEPTH = 8;
    private static final Map<String, List<Stmt>> CACHE =
            new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, List<Stmt>> eldest) {
                    return size() > MAX_CACHE;
                }
            };

    private ServerActionCode() {}

    private static final Set<String> BUILTINS = Set.of(
            "env", "model", "records", "record", "uid", "user", "context", "action",
            "active_model", "active_ids", "active_id", "log", "today", "str", "int",
            "float", "len", "sum", "abs");

    /** Validates a code block syntax and its variable bindings without executing it. */
    public static void validate(String code) {
        List<Stmt> program = parse(code);
        checkVars(program, new java.util.HashSet<>(BUILTINS));
    }

    private static void checkVars(List<Stmt> stmts, Set<String> declared) {
        for (Stmt s : stmts) {
            if (s instanceof Pass) continue;
            if (s instanceof ExprStmt es) checkExprVars(es.expr(), declared);
            else if (s instanceof Return r) { if (r.value() != null) checkExprVars(r.value(), declared); }
            else if (s instanceof Assign a) {
                checkExprVars(a.value(), declared);
                if (a.target() instanceof Var v) declared.add(v.name());
                else if (a.target() instanceof Member m) checkExprVars(m.target(), declared);
                else if (a.target() instanceof Index idx) {
                    checkExprVars(idx.target(), declared);
                    checkExprVars(idx.key(), declared);
                }
            } else if (s instanceof If iff) {
                for (Branch b : iff.branches()) {
                    checkExprVars(b.condition(), declared);
                    checkVars(b.body(), new java.util.HashSet<>(declared));
                }
                checkVars(iff.otherwise(), new java.util.HashSet<>(declared));
            } else if (s instanceof For loop) {
                checkExprVars(loop.iterable(), declared);
                Set<String> scoped = new java.util.HashSet<>(declared);
                scoped.add(loop.variable());
                checkVars(loop.body(), scoped);
            } else if (s instanceof While w) {
                checkExprVars(w.condition(), declared);
                checkVars(w.body(), new java.util.HashSet<>(declared));
            } else if (s instanceof Def d) {
                if (d.name() == null || !d.name().matches("[a-z_][a-z0-9_]*")
                        || BUILTINS.contains(d.name()))
                    throw new IllegalArgumentException("invalid function name: " + d.name());
                Set<String> scoped = new java.util.HashSet<>(declared);
                scoped.add(d.name());
                scoped.addAll(d.params());
                checkVars(d.body(), scoped);
                declared.add(d.name());
            } else if (s instanceof Try t) {
                // Guarded statements are validated at execution time so except can handle
                // runtime validation errors; ACL and neutralization errors are never caught.
                Set<String> scoped = new java.util.HashSet<>(declared);
                if (t.exceptVar() != null) scoped.add(t.exceptVar());
                checkVars(t.handler(), scoped);
            }
        }
    }

    private static void checkExprVars(Expr e, Set<String> declared) {
        if (e instanceof Var v) {
            if (!declared.contains(v.name()))
                throw new IllegalArgumentException("unknown server action variable: " + v.name());
        } else if (e instanceof Lit) {
        } else if (e instanceof ListLit l) {
            for (Expr item : l.items()) checkExprVars(item, declared);
        } else if (e instanceof DictLit d) {
            for (Map.Entry<Expr, Expr> item : d.items()) {
                checkExprVars(item.getKey(), declared);
                checkExprVars(item.getValue(), declared);
            }
        } else if (e instanceof Unary u) {
            checkExprVars(u.operand(), declared);
        } else if (e instanceof Binary b) {
            checkExprVars(b.left(), declared);
            // Short-circuit constants make the right operand unreachable, matching eval(Binary).
            boolean skipRight = b.left() instanceof Lit l
                    && (("and".equals(b.op()) && !Values.bool(l.value()))
                        || ("or".equals(b.op()) && Values.bool(l.value())));
            if (!skipRight) checkExprVars(b.right(), declared);
        } else if (e instanceof Member m) {
            checkExprVars(m.target(), declared);
        } else if (e instanceof Index idx) {
            checkExprVars(idx.target(), declared);
            checkExprVars(idx.key(), declared);
        } else if (e instanceof Call call) {
            checkExprVars(call.target(), declared);
            for (Expr arg : call.args()) checkExprVars(arg, declared);
        }
    }

    /** Parses and executes a server action code block, returning its return value or log summary. */
    public static Object execute(Env env, String code, ServerActionContext ctx) throws Exception {
        List<Stmt> program;
        synchronized (CACHE) { program = CACHE.computeIfAbsent(code, ServerActionCode::parse); }
        String modelName = ctx.model();
        Eval eval = new Eval(env, ctx, modelName);
        Object result = eval.run(program);
        return result == NO_RETURN ? eval.logs : result;
    }

    // ---------- AST ----------

    private sealed interface Expr permits Lit, Var, ListLit, DictLit, Unary, Binary, Member, Call, Index {}
    private record Lit(Object value) implements Expr {}
    private record Var(String name) implements Expr {}
    private record ListLit(List<Expr> items) implements Expr {}
    private record DictLit(List<Map.Entry<Expr, Expr>> items) implements Expr {}
    private record Unary(String op, Expr operand) implements Expr {}
    private record Binary(String op, Expr left, Expr right) implements Expr {}
    private record Member(Expr target, String name) implements Expr {}
    private record Call(Expr target, List<Expr> args) implements Expr {}
    private record Index(Expr target, Expr key) implements Expr {}

    private sealed interface Stmt permits Assign, ExprStmt, If, For, While, Def, Try, Return, Pass {}
    private record Assign(Expr target, Expr value) implements Stmt {}
    private record ExprStmt(Expr expr) implements Stmt {}
    private record If(List<Branch> branches, List<Stmt> otherwise) implements Stmt {}
    private record Branch(Expr condition, List<Stmt> body) {}
    private record For(String variable, Expr iterable, List<Stmt> body) implements Stmt {}
    private record While(Expr condition, List<Stmt> body) implements Stmt {}
    private record Def(String name, List<String> params, List<Stmt> body) implements Stmt {}
    private record Try(List<Stmt> body, String exceptVar, List<Stmt> handler) implements Stmt {}
    private record Return(Expr value) implements Stmt {}
    private record Pass() implements Stmt {}
    private record FunctionValue(String name, List<String> params, List<Stmt> body,
                                 Map<String, Object> closure) {}

    // ---------- Line and token model ----------

    private record Line(int number, int indent, List<String> tokens) {}

    private static List<Stmt> parse(String code) {
        if (code == null || code.isBlank())
            throw new IllegalArgumentException("server action code is blank");
        List<Line> lines = lexLines(code);
        Cursor c = new Cursor(lines, 0);
        List<Stmt> program = block(c, 0);
        if (c.pos < lines.size())
            fail(lines.get(c.pos).number(), "unexpected indentation");
        return List.copyOf(program);
    }

    private static List<Line> lexLines(String code) {
        List<Line> out = new ArrayList<>();
        String[] raw = code.split("\\R", -1);
        List<String> pending = new ArrayList<>();
        int startLine = 0, indent = 0, depth = 0;
        for (int i = 0; i < raw.length; i++) {
            String line = stripComment(raw[i]);
            if (pending.isEmpty() && line.isBlank()) continue;
            if (pending.isEmpty()) {
                startLine = i + 1;
                indent = leadingSpaces(line, startLine);
            }
            List<String> tokens = tokenize(line.substring(indent), i + 1);
            pending.addAll(tokens);
            for (String token : tokens) {
                if (token.equals("(") || token.equals("[") || token.equals("{")) depth++;
                else if (token.equals(")") || token.equals("]") || token.equals("}")) depth--;
            }
            if (depth < 0) fail(i + 1, "unbalanced closing bracket");
            if (depth == 0) {
                if (!pending.isEmpty()) out.add(new Line(startLine, indent, List.copyOf(pending)));
                pending.clear();
            }
        }
        if (depth != 0) fail(startLine, "unterminated bracket");
        if (out.isEmpty()) throw new IllegalArgumentException("server action code is blank");
        return out;
    }

    private static int leadingSpaces(String line, int lineNo) {
        int indent = 0;
        while (indent < line.length() && line.charAt(indent) == ' ') indent++;
        if (indent < line.length() && line.charAt(indent) == '\t')
            fail(lineNo, "server action code must use spaces");
        return indent;
    }

    private static String stripComment(String line) {
        boolean inSingle = false, inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '\'' && !inDouble) inSingle = !inSingle;
            else if (ch == '"' && !inSingle) inDouble = !inDouble;
            else if (ch == '#' && !inSingle && !inDouble) return line.substring(0, i);
        }
        return line;
    }

    static List<String> tokenize(String src, int lineNo) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < src.length()) {
            char ch = src.charAt(i);
            if (Character.isWhitespace(ch)) { i++; continue; }
            if (ch == '\'' || ch == '"') {
                int start = ++i;
                StringBuilder sb = new StringBuilder();
                boolean closed = false;
                while (i < src.length()) {
                    if (src.charAt(i) == '\\' && i + 1 < src.length()) {
                        char next = src.charAt(i + 1);
                        sb.append(switch (next) {
                            case 'n' -> '\n'; case 't' -> '\t'; case 'r' -> '\r';
                            default -> next;
                        });
                        i += 2;
                        continue;
                    }
                    if (src.charAt(i) == ch) { closed = true; i++; break; }
                    sb.append(src.charAt(i++));
                }
                if (!closed) fail(lineNo, "unterminated string literal");
                out.add("STR:" + sb);
                continue;
            }
            if (Character.isDigit(ch) || (ch == '.' && i + 1 < src.length()
                    && Character.isDigit(src.charAt(i + 1)))) {
                int start = i;
                while (i < src.length() && (Character.isDigit(src.charAt(i)) || src.charAt(i) == '.')) i++;
                out.add("NUM:" + src.substring(start, i));
                continue;
            }
            if (Character.isLetter(ch) || ch == '_') {
                int start = i;
                while (i < src.length() && (Character.isLetterOrDigit(src.charAt(i))
                        || src.charAt(i) == '_')) i++;
                out.add("ID:" + src.substring(start, i));
                continue;
            }
            String two = i + 1 < src.length() ? src.substring(i, i + 2) : "";
            if (List.of("==", "!=", ">=", "<=", "&&", "||").contains(two)) {
                out.add(two); i += 2; continue;
            }
            out.add(String.valueOf(ch));
            i++;
        }
        return out;
    }

    private static void fail(int lineNo, String message) {
        throw new IllegalArgumentException("server action code line " + lineNo + ": " + message);
    }

    private static final class Cursor {
        final List<Line> lines;
        int pos;
        Cursor(List<Line> lines, int pos) { this.lines = lines; this.pos = pos; }
        Line peek() { return pos < lines.size() ? lines.get(pos) : null; }
    }

    private static List<Stmt> block(Cursor c, int indent) {
        List<Stmt> out = new ArrayList<>();
        while (c.peek() != null && c.peek().indent() >= indent) {
            Line line = c.peek();
            if (line.indent() != indent)
                fail(line.number(), "unexpected indentation " + line.indent() + ", expected " + indent);
            out.add(statement(c, indent));
        }
        return out;
    }

    private static Stmt statement(Cursor c, int indent) {
        Line line = c.peek();
        int lineNo = line.number();
        List<String> t = line.tokens();
        c.pos++;
        String head = t.get(0);
        if (head.equals("ID:pass") && t.size() == 1) return new Pass();
        if (head.equals("ID:return")) {
            ExprParser p = new ExprParser(t, 1, lineNo);
            Expr value = p.hasNext() ? p.parseOr() : null;
            p.requireEnd();
            return new Return(value);
        }
        if (head.equals("ID:if") || head.equals("ID:elif") || head.equals("ID:else")) {
            if (head.startsWith("ID:else") && !(head.equals("ID:else") && t.size() == 2
                    && t.get(1).equals(":")))
                fail(lineNo, "expected 'else:'");
            List<Branch> branches = new ArrayList<>();
            Expr cond = null;
            if (!head.equals("ID:else")) {
                ExprParser p = new ExprParser(t, 1, lineNo);
                cond = p.parseOr();
                expectColon(p, lineNo);
            } else {
                expectColon(new ExprParser(t, 1, lineNo), lineNo);
            }
            branches.add(new Branch(cond, requireBody(block(c, indent + 4), lineNo)));
            while (c.peek() != null && c.peek().indent() == indent
                    && c.peek().tokens().get(0).equals("ID:elif")) {
                Line next = c.peek();
                c.pos++;
                ExprParser p = new ExprParser(next.tokens(), 1, next.number());
                Expr elifCond = p.parseOr();
                expectColon(p, next.number());
                branches.add(new Branch(elifCond, requireBody(block(c, indent + 4), next.number())));
            }
            List<Stmt> otherwise = List.of();
            if (c.peek() != null && c.peek().indent() == indent
                    && c.peek().tokens().get(0).equals("ID:else")) {
                Line next = c.peek();
                c.pos++;
                expectColon(new ExprParser(next.tokens(), 1, next.number()), next.number());
                otherwise = requireBody(block(c, indent + 4), next.number());
            }
            return new If(branches, otherwise);
        }
        if (head.equals("ID:for")) {
            if (t.size() < 5 || !t.get(2).equals("ID:in"))
                fail(lineNo, "expected 'for <name> in <expr>:'");
            String variable = t.get(1).startsWith("ID:") ? t.get(1).substring(3) : null;
            if (variable == null || Set.of("env", "model", "records", "record", "uid", "context")
                    .contains(variable))
                fail(lineNo, "invalid loop variable");
            ExprParser p = new ExprParser(t, 3, lineNo);
            Expr iterable = p.parseOr();
            expectColon(p, lineNo);
            return new For(variable, iterable, requireBody(block(c, indent + 4), lineNo));
        }
        if (head.equals("ID:while")) {
            ExprParser p = new ExprParser(t, 1, lineNo);
            Expr cond = p.parseOr();
            expectColon(p, lineNo);
            return new While(cond, requireBody(block(c, indent + 4), lineNo));
        }
        if (head.equals("ID:def")) {
            String name = t.size() > 1 && t.get(1).startsWith("ID:") ? t.get(1).substring(3) : null;
            if (name == null || t.size() < 4 || !t.get(2).equals("("))
                fail(lineNo, "expected 'def <name>(<params>):'");
            List<String> params = new ArrayList<>();
            int i = 3;
            while (i < t.size() && !t.get(i).equals(")")) {
                String tok = t.get(i++);
                if (!tok.startsWith("ID:"))
                    fail(lineNo, "invalid parameter: " + tok);
                params.add(tok.substring(3));
                if (i < t.size() && t.get(i).equals(",")) i++;
                else break;
            }
            if (i >= t.size() || !t.get(i).equals(")"))
                fail(lineNo, "expected ')' in function declaration");
            expectColon(new ExprParser(t, i + 1, lineNo), lineNo);
            return new Def(name, List.copyOf(params), requireBody(block(c, indent + 4), lineNo));
        }
        if (head.equals("ID:try")) {
            expectColon(new ExprParser(t, 1, lineNo), lineNo);
            List<Stmt> body = requireBody(block(c, indent + 4), lineNo);
            String exceptVar = null;
            List<Stmt> handler = List.of();
            if (c.peek() != null && c.peek().indent() == indent
                    && c.peek().tokens().get(0).equals("ID:except")) {
                Line next = c.peek();
                c.pos++;
                List<String> nt = next.tokens();
                int from = 1;
                if (nt.size() > 2 && nt.get(1).equals("ID:as") && nt.get(2).startsWith("ID:")) {
                    exceptVar = nt.get(2).substring(3);
                    from = 3;
                } else if (nt.size() > 2 && nt.get(1).startsWith("ID:") && nt.get(2).equals("ID:as")) {
                    exceptVar = nt.get(1).substring(3);
                    from = 3;
                }
                expectColon(new ExprParser(nt, from, next.number()), next.number());
                handler = requireBody(block(c, indent + 4), next.number());
            }
            return new Try(body, exceptVar, handler);
        }
        int eq = assignmentAt(t);
        if (eq > 0) {
            ExprParser lp = new ExprParser(t.subList(0, eq), 0, lineNo);
            Expr target = lp.parsePostfix();
            lp.requireEnd();
            if (!(target instanceof Var || target instanceof Member || target instanceof Index))
                fail(lineNo, "invalid assignment target");
            ExprParser rp = new ExprParser(t, eq + 1, lineNo);
            Expr value = rp.parseOr();
            rp.requireEnd();
            return new Assign(target, value);
        }
        ExprParser p = new ExprParser(t, 0, lineNo);
        Expr expr = p.parseOr();
        p.requireEnd();
        return new ExprStmt(expr);
    }

    /** Finds a top-level single '=' assignment operator, ignoring comparisons and bracket nesting. */
    private static int assignmentAt(List<String> t) {
        int depth = 0;
        for (int i = 0; i < t.size(); i++) {
            String s = t.get(i);
            if (s.equals("(") || s.equals("[") || s.equals("{")) depth++;
            else if (s.equals(")") || s.equals("]") || s.equals("}")) depth--;
            else if (depth == 0 && s.equals("=")) return i;
        }
        return -1;
    }

    private static List<Stmt> requireBody(List<Stmt> body, int lineNo) {
        if (body.isEmpty()) fail(lineNo, "expected an indented block");
        return body;
    }

    private static void expectColon(ExprParser p, int lineNo) {
        if (!p.eat(":")) fail(lineNo, "expected ':' at end of block header");
        p.requireEnd();
    }

    // ---------- Expression parser ----------

    private static final class ExprParser {
        final List<String> t;
        int p;
        final int lineNo;

        ExprParser(List<String> t, int p, int lineNo) {
            this.t = t; this.p = p; this.lineNo = lineNo;
        }

        boolean hasNext() { return p < t.size(); }
        boolean eat(String s) { if (p < t.size() && t.get(p).equals(s)) { p++; return true; } return false; }
        String peek() { return p < t.size() ? t.get(p) : "EOF"; }
        String next() { return p < t.size() ? t.get(p++) : failMissing(); }
        String failMissing() { fail(lineNo, "unexpected end of expression"); return ""; }
        void requireEnd() { if (hasNext()) fail(lineNo, "unexpected token: " + peek()); }

        Expr parseOr() {
            Expr left = parseAnd();
            while (eat("ID:or") || eat("||")) left = new Binary("or", left, parseAnd());
            return left;
        }

        Expr parseAnd() {
            Expr left = parseNot();
            while (eat("ID:and") || eat("&&")) left = new Binary("and", left, parseNot());
            return left;
        }

        Expr parseNot() {
            if (eat("ID:not") || eat("!")) return new Unary("not", parseNot());
            return parseCmp();
        }

        Expr parseCmp() {
            Expr left = parseAdd();
            while (true) {
                String op = peek();
                if (List.of("==", "!=", ">=", "<=", ">", "<", "=").contains(op)) {
                    p++;
                    left = new Binary(op.equals("=") ? "==" : op, left, parseAdd());
                } else if (eat("ID:in")) {
                    left = new Binary("in", left, parseAdd());
                } else break;
            }
            return left;
        }

        Expr parseAdd() {
            Expr left = parseMul();
            while (peek().equals("+") || peek().equals("-")) {
                String op = next();
                left = new Binary(op, left, parseMul());
            }
            return left;
        }

        Expr parseMul() {
            Expr left = parseUnary();
            while (peek().equals("*") || peek().equals("/") || peek().equals("%")) {
                String op = next();
                left = new Binary(op, left, parseUnary());
            }
            return left;
        }

        Expr parseUnary() {
            if (eat("-")) return new Unary("-", parseUnary());
            if (eat("+")) return parseUnary();
            return parsePostfix();
        }

        Expr parsePostfix() {
            Expr expr = parsePrimary();
            while (true) {
                if (eat(".")) {
                    String name = next();
                    if (!name.startsWith("ID:"))
                        fail(lineNo, "expected member name after '.'");
                    expr = new Member(expr, name.substring(3));
                } else if (eat("(")) {
                    List<Expr> args = new ArrayList<>();
                    if (!peek().equals(")")) {
                        args.add(parseOr());
                        while (eat(",")) args.add(parseOr());
                    }
                    if (!eat(")")) fail(lineNo, "missing ')' in call");
                    expr = new Call(expr, args);
                } else if (eat("[")) {
                    Expr key = parseOr();
                    if (!eat("]")) fail(lineNo, "missing ']' in subscript");
                    expr = new Index(expr, key);
                } else break;
            }
            return expr;
        }

        Expr parsePrimary() {
            String tok = next();
            if (tok.startsWith("NUM:")) {
                double v = Double.parseDouble(tok.substring(4));
                return new Lit(v == Math.rint(v) ? (Object) (int) v : v);
            }
            if (tok.startsWith("STR:")) return new Lit(tok.substring(4));
            if (tok.startsWith("ID:")) {
                String name = tok.substring(3);
                return switch (name) {
                    case "True", "true" -> new Lit(Boolean.TRUE);
                    case "False", "false" -> new Lit(Boolean.FALSE);
                    case "None", "null" -> new Lit(null);
                    default -> new Var(name);
                };
            }
            if (tok.equals("(")) {
                Expr inner = parseOr();
                if (!eat(")")) fail(lineNo, "missing ')'");
                return inner;
            }
            if (tok.equals("[")) {
                List<Expr> items = new ArrayList<>();
                if (!peek().equals("]")) {
                    items.add(parseOr());
                    while (eat(",")) {
                        if (peek().equals("]")) break;
                        items.add(parseOr());
                    }
                }
                if (!eat("]")) fail(lineNo, "missing ']' in list literal");
                return new ListLit(items);
            }
            if (tok.equals("{")) {
                List<Map.Entry<Expr, Expr>> items = new ArrayList<>();
                if (!peek().equals("}")) {
                    do {
                        Expr key = parseOr();
                        if (!eat(":")) fail(lineNo, "expected ':' in dict literal");
                        items.add(Map.entry(key, parseOr()));
                    } while (eat(",") && !peek().equals("}"));
                }
                if (!eat("}")) fail(lineNo, "missing '}' in dict literal");
                return new DictLit(items);
            }
            fail(lineNo, "unexpected token: " + tok);
            return new Lit(null);
        }
    }

    // ---------- Runtime bindings ----------

    /** Scratchpad API bound to {@code env} inside a server action code block. */
    public static final class EnvApi {
        private final Env env;
        private final List<String> logs;
        EnvApi(Env env, List<String> logs) { this.env = env; this.logs = logs; }
        public int uid() { return env.uid; }
        public ModelApi model(String name) { return new ModelApi(env, logs, name); }
        public Object ref(String xmlid) {
            XmlIds.Ref ref = XmlIds.ref(env, xmlid);
            return new RecordApi(env, logs, ref.model(), ref.resId());
        }
        public void log(Object value) { logs.add(value == null ? "null" : String.valueOf(value)); }
    }

    /** Scratchpad API bound to {@code model} inside a server action code block. */
    public static final class ModelApi {
        private final Env env;
        private final List<String> logs;
        private final String name;
        ModelApi(Env env, List<String> logs, String name) {
            if (name == null || env.reg.model(name) == null)
                throw new IllegalArgumentException("unknown server action model: " + name);
            this.env = env; this.logs = logs; this.name = name;
        }
        public String name() { return name; }
        public RecordApi create(Map<String, Object> vals) throws Exception {
            return new RecordApi(env, logs, name, env.create(name, vals));
        }
        public RecordSetApi browse(Object ids) throws Exception {
            return new RecordSetApi(env, logs, name, Values.idsOf(ids));
        }
        public RecordSetApi search(Object domain) throws Exception {
            return new RecordSetApi(env, logs, name, env.search(name, Query.of().domain(domainList(domain))));
        }
        public List<Map<String, Object>> search_read(Object domain, Object fields) throws Exception {
            return env.searchRead(name, Query.of().domain(domainList(domain)), stringList(fields));
        }
        public List<Map<String, Object>> read_group(Object domain, Object groupBy) throws Exception {
            return env.readGroup(name, Query.of().domain(domainList(domain)),
                    stringList(groupBy), List.of());
        }
        public int count(Object domain) throws Exception {
            return env.searchCount(name, Query.of().domain(domainList(domain)));
        }
        public Object invoke(String method, Object... args) throws Exception {
            return env.invoke(name, List.of(), method, args);
        }
    }

    /** Scratchpad API bound to {@code records} inside a server action code block. */
    public static final class RecordSetApi implements Iterable<RecordApi> {
        private final Env env;
        private final List<String> logs;
        private final String name;
        private final List<Integer> ids;
        RecordSetApi(Env env, List<String> logs, String name, List<Integer> ids) {
            this.env = env; this.logs = logs; this.name = name; this.ids = List.copyOf(ids);
        }
        public List<Integer> ids() { return ids; }
        public String name() { return name; }
        public boolean write(Map<String, Object> vals) throws Exception {
            if (!ids.isEmpty()) env.write(name, ids, vals);
            return true;
        }
        public boolean unlink() throws Exception {
            if (!ids.isEmpty()) env.unlink(name, ids);
            return true;
        }
        public List<Map<String, Object>> read(Object fields) throws Exception {
            List<Map<String, Object>> out = new ArrayList<>();
            List<String> cols = stringList(fields);
            for (int id : ids) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", id);
                for (String f : cols) row.put(f, env.read(name, id, f));
                out.add(row);
            }
            return out;
        }
        public RecordApi ensure_one() {
            if (ids.size() != 1) throw new IllegalArgumentException("expected a single record");
            return new RecordApi(env, logs, name, ids.get(0));
        }
        public List<Object> mapped(String field) throws Exception {
            List<Object> out = new ArrayList<>();
            for (int id : ids) out.add(env.read(name, id, field));
            return out;
        }
        public Object action(String method, Object... args) throws Exception {
            return env.invoke(name, ids, method, args);
        }
        @Override public java.util.Iterator<RecordApi> iterator() {
            return ids.stream().map(id -> new RecordApi(env, logs, name, id)).iterator();
        }
    }

    /** Scratchpad API bound to {@code record} inside a server action code block. */
    public static final class RecordApi {
        private final Env env;
        private final List<String> logs;
        private final String name;
        private final int id;
        RecordApi(Env env, List<String> logs, String name, int id) {
            this.env = env; this.logs = logs; this.name = name; this.id = id;
        }
        public int id() { return id; }
        public String name() { return name; }
        public Object get(String field) throws Exception { return env.read(name, id, field); }
        public boolean write(Map<String, Object> vals) throws Exception {
            env.write(name, List.of(id), vals);
            return true;
        }
        public boolean unlink() throws Exception {
            env.unlink(name, List.of(id));
            return true;
        }
        public Object action(String method, Object... args) throws Exception {
            return env.invoke(name, List.of(id), method, args);
        }
    }

    // ---------- Evaluator ----------

    private static final Object NO_RETURN = new Object();

    private static final class Eval {
        final Env env;
        final ServerActionContext ctx;
        final List<String> logs = new ArrayList<>();
        final Map<String, Object> vars = new LinkedHashMap<>();
        int steps;
        Eval parent;
        int depth;

        int tick() { return parent == null ? ++steps : parent.tick(); }

        Eval(Env env, ServerActionContext ctx, String modelName) {
            this.env = env; this.ctx = ctx;
            EnvApi envApi = new EnvApi(env, logs);
            vars.put("env", envApi);
            vars.put("uid", env.uid);
            vars.put("user", Map.of("id", env.uid));
            vars.put("context", ctx.context());
            vars.put("action", ctx.action());
            vars.put("active_model", ctx.activeModel());
            vars.put("active_ids", ctx.ids());
            vars.put("active_id", ctx.ids().isEmpty() ? null : ctx.ids().get(0));
            vars.put("log", (java.util.function.Function<Object, Object>) v -> {
                logs.add(v == null ? "null" : String.valueOf(v));
                return v;
            });
            vars.put("today", (java.util.function.Supplier<String>) () -> LocalDate.now().toString());
            vars.put("str", (java.util.function.Function<Object, Object>) v -> v == null ? "None" : String.valueOf(v));
            vars.put("int", (java.util.function.Function<Object, Object>) v -> (int) Values.num(v));
            vars.put("float", (java.util.function.Function<Object, Object>) v -> Values.num(v));
            vars.put("len", (java.util.function.Function<Object, Object>) v -> length(v));
            vars.put("sum", (java.util.function.Function<Object, Object>) v -> {
                java.math.BigDecimal s = java.math.BigDecimal.ZERO;
                for (Object o : flatten(v)) {
                    try { s = s.add(DecimalMath.of(o)); }
                    catch (IllegalArgumentException ignored) { /* non-numeric values sum as zero */ }
                }
                java.math.BigDecimal whole = s.stripTrailingZeros();
                return whole.scale() <= 0
                        && whole.abs().compareTo(java.math.BigDecimal.valueOf(Integer.MAX_VALUE)) <= 0
                        ? (Object) whole.intValueExact() : s.doubleValue();
            });
            vars.put("abs", (java.util.function.Function<Object, Object>) v -> Math.abs(Values.num(v)));
            if (modelName != null && env.reg.model(modelName) != null) {
                ModelApi model = new ModelApi(env, logs, modelName);
                RecordSetApi records = new RecordSetApi(env, logs, modelName, ctx.ids());
                vars.put("model", model);
                vars.put("records", records);
                vars.put("record", ctx.ids().isEmpty() ? null : new RecordApi(env, logs, modelName, ctx.ids().get(0)));
            } else {
                vars.put("model", null);
                vars.put("records", null);
                vars.put("record", null);
            }
        }

        Object run(List<Stmt> program) throws Exception {
            return execAll(program);
        }

        private Object execAll(List<Stmt> stmts) throws Exception {
            for (Stmt s : stmts) {
                if (tick() > MAX_STEPS)
                    throw new IllegalArgumentException("server action code step limit exceeded");
                Object signal = exec(s);
                if (signal != NO_RETURN) return signal;
            }
            return NO_RETURN;
        }

        private Object exec(Stmt s) throws Exception {
            if (s instanceof Pass) return NO_RETURN;
            if (s instanceof ExprStmt es) { eval(es.expr()); return NO_RETURN; }
            if (s instanceof Return r) return r.value() == null ? null : eval(r.value());
            if (s instanceof Assign a) {
                Object value = eval(a.value());
                if (a.target() instanceof Var v) {
                    if (Set.of("env", "model", "records", "record", "uid").contains(v.name()))
                        throw new IllegalArgumentException("cannot reassign built-in binding: " + v.name());
                    vars.put(v.name(), value);
                } else if (a.target() instanceof Member m) {
                    Object target = eval(m.target());
                    if (target instanceof RecordApi rec) rec.write(Map.of(m.name(), value));
                    else if (target instanceof Map<?, ?> map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> writable = (Map<String, Object>) map;
                        writable.put(m.name(), value);
                    } else throw new IllegalArgumentException("cannot assign field on " + typeOf(target));
                } else if (a.target() instanceof Index idx) {
                    Object target = eval(idx.target());
                    if (target instanceof Map<?, ?> map) {
                        @SuppressWarnings("unchecked")
                        Map<Object, Object> writable = (Map<Object, Object>) map;
                        writable.put(eval(idx.key()), value);
                    } else throw new IllegalArgumentException("cannot assign index on " + typeOf(target));
                } else throw new IllegalArgumentException("invalid assignment target");
                return NO_RETURN;
            }
            if (s instanceof If iff) {
                for (Branch b : iff.branches()) {
                    if (Values.bool(eval(b.condition()))) return execAll(b.body());
                }
                return execAll(iff.otherwise());
            }
            if (s instanceof For loop) {
                Object iterable = eval(loop.iterable());
                int iterations = 0;
                for (Object item : toIterable(iterable)) {
                    if (++iterations > MAX_LOOP_ITERATIONS)
                        throw new IllegalArgumentException("server action code loop limit exceeded");
                    if (tick() > MAX_STEPS)
                        throw new IllegalArgumentException("server action code step limit exceeded");
                    vars.put(loop.variable(), item);
                    Object signal = execAll(loop.body());
                    if (signal != NO_RETURN) return signal;
                }
                return NO_RETURN;
            }
            if (s instanceof While w) {
                int iterations = 0;
                while (Values.bool(eval(w.condition()))) {
                    if (++iterations > MAX_LOOP_ITERATIONS)
                        throw new IllegalArgumentException("server action code loop limit exceeded");
                    if (tick() > MAX_STEPS)
                        throw new IllegalArgumentException("server action code step limit exceeded");
                    Object signal = execAll(w.body());
                    if (signal != NO_RETURN) return signal;
                }
                return NO_RETURN;
            }
            if (s instanceof Def d) {
                vars.put(d.name(), new FunctionValue(d.name(), d.params(), d.body(),
                        new LinkedHashMap<>(vars)));
                return NO_RETURN;
            }
            if (s instanceof Try t) {
                try { return execAll(t.body()); }
                catch (IllegalArgumentException e) {
                    if (e.getMessage() != null && e.getMessage().contains("limit exceeded")) throw e;
                    if (t.exceptVar() != null) vars.put(t.exceptVar(), e.getMessage());
                    return execAll(t.handler());
                }
            }
            throw new IllegalStateException("unknown statement: " + s);
        }

        private Object eval(Expr e) throws Exception {
            if (e instanceof Lit l) return l.value();
            if (e instanceof Var v) {
                if (!vars.containsKey(v.name()))
                    throw new IllegalArgumentException("unknown server action variable: " + v.name());
                return vars.get(v.name());
            }
            if (e instanceof ListLit l) {
                List<Object> out = new ArrayList<>();
                for (Expr item : l.items()) out.add(eval(item));
                return out;
            }
            if (e instanceof DictLit d) {
                Map<String, Object> out = new LinkedHashMap<>();
                for (Map.Entry<Expr, Expr> item : d.items())
                    out.put(String.valueOf(eval(item.getKey())), eval(item.getValue()));
                return out;
            }
            if (e instanceof Unary u) {
                if (u.op().equals("not")) return !Values.bool(eval(u.operand()));
                try { return DecimalMath.of(eval(u.operand())).negate().doubleValue(); }
                catch (IllegalArgumentException ignored) { return 0.0; }
            }
            if (e instanceof Binary b) {
                if ("or".equals(b.op())) {
                    Object a = eval(b.left());
                    return Values.bool(a) ? a : eval(b.right());
                }
                if ("and".equals(b.op())) {
                    Object a = eval(b.left());
                    return Values.bool(a) ? eval(b.right()) : a;
                }
                Object a = eval(b.left()), c = eval(b.right());
                return switch (b.op()) {
                    case "or" -> Values.bool(a) ? a : c;
                    case "and" -> Values.bool(a) ? c : a;
                    case "==" -> eq(a, c);
                    case "!=" -> !eq(a, c);
                    case ">" -> cmp(a, c) > 0;
                    case ">=" -> cmp(a, c) >= 0;
                    case "<" -> cmp(a, c) < 0;
                    case "<=" -> cmp(a, c) <= 0;
                    case "in" -> contains(a, c);
                    case "+" -> (a instanceof String || c instanceof String)
                            ? String.valueOf(a) + String.valueOf(c)
                            : DecimalMath.add(Values.num(a), Values.num(c));
                    case "-" -> DecimalMath.subtract(Values.num(a), Values.num(c));
                    case "*" -> DecimalMath.multiply(Values.num(a), Values.num(c));
                    case "/" -> Values.num(c) == 0 ? 0.0 : DecimalMath.divide(Values.num(a), Values.num(c));
                    case "%" -> {
                        double right = Values.num(c);
                        if (right == 0) yield 0.0;
                        java.math.BigDecimal dividend = DecimalMath.of(Values.num(a)), divisor = DecimalMath.of(right);
                        java.math.BigDecimal quotient = DecimalMath.of(dividend)
                                .divide(divisor, 0, java.math.RoundingMode.FLOOR);
                        yield dividend.subtract(divisor.multiply(quotient)).doubleValue();
                    }
                    default -> throw new IllegalArgumentException("unknown operator: " + b.op());
                };
            }
            if (e instanceof Member m) return member(eval(m.target()), m.name());
            if (e instanceof Index idx) return index(eval(idx.target()), eval(idx.key()));
            if (e instanceof Call call) return invoke(call.target(), call.args());
            throw new IllegalStateException("unknown expression: " + e);
        }

        private Object invoke(Expr target, List<Expr> argExprs) throws Exception {
            List<Object> args = new ArrayList<>();
            for (Expr a : argExprs) args.add(eval(a));
            if (target instanceof Var v && vars.get(v.name()) instanceof java.util.function.Function<?, ?> fn) {
                @SuppressWarnings("unchecked")
                java.util.function.Function<Object, Object> f = (java.util.function.Function<Object, Object>) fn;
                return f.apply(args.isEmpty() ? null : args.get(0));
            }
            if (target instanceof Var v && vars.get(v.name()) instanceof java.util.function.Supplier<?> sup) {
                return sup.get();
            }
            if (target instanceof Var v && vars.get(v.name()) instanceof FunctionValue fn) {
                if (args.size() != fn.params().size())
                    throw new IllegalArgumentException("function " + fn.name() + " expects "
                            + fn.params().size() + " arguments");
                if (depth >= MAX_CALL_DEPTH)
                    throw new IllegalArgumentException("server action call depth limit exceeded");
                Eval child = new Eval(env, ctx, vars.get("model") instanceof ModelApi m ? m.name() : null);
                child.parent = this;
                child.depth = depth + 1;
                child.vars.putAll(fn.closure());
                for (int i = 0; i < fn.params().size(); i++)
                    child.vars.put(fn.params().get(i), args.get(i));
                Object out = child.execAll(fn.body());
                return out == NO_RETURN ? null : out;
            }
            Object receiver = target instanceof Member m ? eval(m.target()) : eval(target);
            String name = target instanceof Member m ? m.name() : null;
            if (receiver instanceof EnvApi envApi) {
                return switch (name) {
                    case "model" -> envApi.model(str(args, 0));
                    case "ref" -> envApi.ref(str(args, 0));
                    case "log" -> { envApi.log(args.isEmpty() ? null : args.get(0)); yield true; }
                    case "uid" -> envApi.uid();
                    default -> throw new IllegalArgumentException("unknown env method: " + name);
                };
            }
            if (receiver instanceof ModelApi model) {
                return switch (name) {
                    case "create" -> model.create(map(args, 0));
                    case "browse" -> model.browse(args.isEmpty() ? List.of() : args.get(0));
                    case "search" -> model.search(args.isEmpty() ? List.of() : args.get(0));
                    case "search_read" -> model.search_read(args.size() > 0 ? args.get(0) : List.of(),
                            args.size() > 1 ? args.get(1) : List.of());
                    case "read_group" -> model.read_group(args.size() > 0 ? args.get(0) : List.of(),
                            args.size() > 1 ? args.get(1) : List.of());
                    case "count" -> model.count(args.isEmpty() ? List.of() : args.get(0));
                    case "invoke" -> model.invoke(str(args, 0),
                            args.size() > 1 ? args.subList(1, args.size()).toArray() : new Object[0]);
                    default -> throw new IllegalArgumentException("unknown model method: " + name);
                };
            }
            if (receiver instanceof RecordSetApi set) {
                return switch (name) {
                    case "write" -> set.write(map(args, 0));
                    case "unlink" -> set.unlink();
                    case "read" -> set.read(args.isEmpty() ? List.of() : args.get(0));
                    case "ensure_one" -> set.ensure_one();
                    case "mapped" -> set.mapped(str(args, 0));
                    case "action" -> set.action(str(args, 0),
                            args.size() > 1 ? args.subList(1, args.size()).toArray() : new Object[0]);
                    default -> throw new IllegalArgumentException("unknown records method: " + name);
                };
            }
            if (receiver instanceof RecordApi rec) {
                return switch (name) {
                    case "get" -> rec.get(str(args, 0));
                    case "write" -> rec.write(map(args, 0));
                    case "unlink" -> rec.unlink();
                    case "action" -> rec.action(str(args, 0),
                            args.size() > 1 ? args.subList(1, args.size()).toArray() : new Object[0]);
                    default -> throw new IllegalArgumentException("unknown record method: " + name);
                };
            }
            throw new IllegalArgumentException("cannot call '" + name + "' on " + typeOf(receiver));
        }

        private Object member(Object target, String name) throws Exception {
            if (target == null) throw new IllegalArgumentException("cannot access field '" + name + "' on None");
            if (target instanceof EnvApi e) return switch (name) {
                case "uid" -> e.uid(); default -> throw new IllegalArgumentException("unknown env attribute: " + name); };
            if (target instanceof ModelApi m) return switch (name) {
                case "_name" -> m.name(); default -> throw new IllegalArgumentException("unknown model attribute: " + name); };
            if (target instanceof RecordSetApi s) return switch (name) {
                case "ids" -> s.ids(); case "_name" -> s.name();
                default -> throw new IllegalArgumentException("unknown records attribute: " + name); };
            if (target instanceof RecordApi r) return switch (name) {
                case "id" -> r.id(); case "_name" -> r.name();
                default -> r.get(name); };
            if (target instanceof Map<?, ?> m) return m.get(name);
            throw new IllegalArgumentException("cannot access field '" + name + "' on " + typeOf(target));
        }

        private Object index(Object target, Object key) {
            if (target instanceof Map<?, ?> m) return m.get(key);
            if (target instanceof List<?> l && key instanceof Number n)
                return n.intValue() >= 0 && n.intValue() < l.size() ? l.get(n.intValue()) : null;
            throw new IllegalArgumentException("cannot index " + typeOf(target));
        }
    }

    // ---------- Value helpers ----------

    private static List<Object> toIterable(Object value) {
        if (value == null) return List.of();
        if (value instanceof RecordSetApi set) {
            List<Object> out = new ArrayList<>();
            for (RecordApi r : set) out.add(r);
            return out;
        }
        if (value instanceof Collection<?> c) return new ArrayList<>(c);
        throw new IllegalArgumentException("not iterable: " + typeOf(value));
    }

    private static List<Object> flatten(Object v) {
        if (v == null) return List.of();
        if (v instanceof Collection<?> c) return new ArrayList<>(c);
        if (v instanceof RecordSetApi s) return new ArrayList<>(s.ids());
        return List.of(v);
    }

    private static int length(Object v) {
        if (v == null) return 0;
        if (v instanceof Collection<?> c) return c.size();
        if (v instanceof RecordSetApi s) return s.ids().size();
        if (v instanceof Map<?, ?> m) return m.size();
        return v.toString().length();
    }

    private static List<Object> domainList(Object o) {
        if (o instanceof List<?> l) return new ArrayList<>(l);
        throw new IllegalArgumentException("domain must be a list");
    }

    private static List<String> stringList(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l)
            for (Object x : l) out.add(String.valueOf(x));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(List<Object> args, int i) {
        if (args.size() <= i || !(args.get(i) instanceof Map<?, ?> m))
            throw new IllegalArgumentException("argument " + i + " must be an object");
        return (Map<String, Object>) m;
    }

    private static String str(List<Object> args, int i) {
        if (args.size() <= i || args.get(i) == null)
            throw new IllegalArgumentException("argument " + i + " is required");
        return String.valueOf(args.get(i));
    }

    private static boolean eq(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (a instanceof Number || b instanceof Number) return DecimalMath.equalsLoose(a, b);
        return a.equals(b);
    }

    private static int cmp(Object a, Object b) {
        if (a instanceof Number || b instanceof Number)
            return DecimalMath.compareLoose(a, b);
        if (a == null || b == null) return a == b ? 0 : -1;
        return String.valueOf(a).compareTo(String.valueOf(b));
    }

    private static boolean contains(Object needle, Object haystack) {
        for (Object o : flatten(haystack))
            if (eq(needle, o) || (o instanceof Map<?, ?> m && m.containsKey(needle))) return true;
        return false;
    }

    private static String typeOf(Object o) {
        return o == null ? "None" : o.getClass().getSimpleName();
    }
}
