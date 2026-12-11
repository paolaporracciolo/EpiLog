package org.epilogtool.io;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.colomoto.biolqm.LogicalModel;
import org.colomoto.biolqm.LogicalModelImpl;
import org.colomoto.biolqm.NodeInfo;
import org.colomoto.mddlib.MDDManager;
import org.colomoto.mddlib.internal.MDDStoreImpl;
import org.colomoto.mddlib.operators.MDDBaseOperators;

/**
 * Minimal reader of MaBoSS .bnd files: builds a Boolean LogicalModel from the
 * "logic" rule of each node. Everything else in the file (rate_up, rate_down,
 * other attributes) is ignored. Meant to be replaced by a bioLQM MaBoSS import
 * once available.
 *
 * A node without a logic rule, or whose rule is the node itself, is an input.
 */
public class MaBoSSBndImport {

	private static final Pattern NODE_BLOCK = Pattern.compile("\\bnode\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\{([^}]*)\\}",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern LOGIC = Pattern.compile("\\s*logic\\s*=(.*)",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	public static LogicalModel load(File bndFile) throws IOException {
		return fromText(new String(Files.readAllBytes(bndFile.toPath()), StandardCharsets.UTF_8));
	}

	public static LogicalModel fromText(String bndText) throws IOException {
		String text = bndText.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " ");

		// node name -> logic rule (null if the node has none)
		Map<String, String> rules = new LinkedHashMap<String, String>();
		Matcher block = NODE_BLOCK.matcher(text);
		while (block.find()) {
			String node = block.group(1);
			if (rules.containsKey(node)) {
				throw new IOException("Node '" + node + "' is declared twice");
			}
			String rule = null;
			for (String statement : block.group(2).split(";")) {
				Matcher logic = LOGIC.matcher(statement);
				if (logic.matches()) {
					rule = logic.group(1).trim();
				}
			}
			rules.put(node, rule);
		}
		if (rules.isEmpty()) {
			throw new IOException("No node found in the .bnd file");
		}

		Map<String, NodeInfo> nodes = new LinkedHashMap<String, NodeInfo>();
		for (String name : rules.keySet()) {
			NodeInfo node = new NodeInfo(name, (byte) 1);
			String rule = rules.get(name);
			node.setInput(rule == null || rule.replaceAll("[()\\s]", "").equals(name));
			nodes.put(name, node);
		}

		List<NodeInfo> variables = new ArrayList<NodeInfo>(nodes.values());
		MDDManager ddm = new MDDStoreImpl(variables, 2);
		int[] functions = new int[variables.size()];
		for (int i = 0; i < variables.size(); i++) {
			NodeInfo node = variables.get(i);
			if (node.isInput()) {
				functions[i] = ddm.getVariableForKey(node).getNode(0, 1);
				continue;
			}
			try {
				functions[i] = new RuleParser(rules.get(node.getNodeID()), nodes, ddm).parse();
			} catch (IllegalArgumentException e) {
				throw new IOException("Node '" + node.getNodeID() + "': " + e.getMessage());
			}
		}
		return new LogicalModelImpl(variables, ddm, functions);
	}

	/**
	 * Recursive descent parser of a MaBoSS logic rule, directly into an MDD.
	 * Priority: NOT > AND > XOR > OR. Accepts AND/&/&&, OR/|/||, XOR/^, NOT/!,
	 * parentheses, node names and the constants 0, 1, TRUE, FALSE.
	 */
	private static class RuleParser {
		private static final Pattern TOKEN = Pattern.compile("\\s*(&&|\\|\\||[&|^!()]|[A-Za-z0-9_]+)");

		private final String rule;
		private final Map<String, NodeInfo> nodes;
		private final MDDManager ddm;
		private final List<String> tokens = new ArrayList<String>();
		private int pos = 0;

		RuleParser(String rule, Map<String, NodeInfo> nodes, MDDManager ddm) {
			this.rule = rule;
			this.nodes = nodes;
			this.ddm = ddm;
			Matcher m = TOKEN.matcher(rule);
			int end = 0;
			while (m.lookingAt()) {
				this.tokens.add(m.group(1));
				end = m.end();
				m.region(end, rule.length());
			}
			if (!rule.substring(end).trim().isEmpty()) {
				throw new IllegalArgumentException("unsupported syntax in '" + rule + "'");
			}
		}

		int parse() {
			int f = this.parseOr();
			if (this.pos < this.tokens.size()) {
				throw new IllegalArgumentException("unexpected '" + this.tokens.get(this.pos) + "' in '" + rule + "'");
			}
			return f;
		}

		private boolean accept(String... alternatives) {
			if (this.pos < this.tokens.size()) {
				for (String a : alternatives) {
					if (this.tokens.get(this.pos).equalsIgnoreCase(a)) {
						this.pos++;
						return true;
					}
				}
			}
			return false;
		}

		private int parseOr() {
			int f = this.parseXor();
			while (this.accept("OR", "|", "||")) {
				f = MDDBaseOperators.OR.combine(this.ddm, f, this.parseXor());
			}
			return f;
		}

		private int parseXor() {
			int f = this.parseAnd();
			while (this.accept("XOR", "^")) {
				int g = this.parseAnd();
				f = MDDBaseOperators.OR.combine(this.ddm, MDDBaseOperators.AND.combine(this.ddm, f, this.ddm.not(g)),
						MDDBaseOperators.AND.combine(this.ddm, this.ddm.not(f), g));
			}
			return f;
		}

		private int parseAnd() {
			int f = this.parseUnary();
			while (this.accept("AND", "&", "&&")) {
				f = MDDBaseOperators.AND.combine(this.ddm, f, this.parseUnary());
			}
			return f;
		}

		private int parseUnary() {
			if (this.accept("NOT", "!")) {
				return this.ddm.not(this.parseUnary());
			}
			if (this.accept("(")) {
				int f = this.parseOr();
				if (!this.accept(")")) {
					throw new IllegalArgumentException("missing ')' in '" + rule + "'");
				}
				return f;
			}
			if (this.pos >= this.tokens.size()) {
				throw new IllegalArgumentException("incomplete rule '" + rule + "'");
			}
			String token = this.tokens.get(this.pos++);
			if (token.equals("1") || token.equalsIgnoreCase("TRUE")) {
				return 1;
			}
			if (token.equals("0") || token.equalsIgnoreCase("FALSE")) {
				return 0;
			}
			NodeInfo node = this.nodes.get(token);
			if (node == null) {
				throw new IllegalArgumentException("unknown node '" + token + "' in '" + rule + "'");
			}
			return this.ddm.getVariableForKey(node).getNode(0, 1);
		}
	}
}
