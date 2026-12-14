/**
 * (c) 2009 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package org.eventb.texteditor.ui.editor.quickfix;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eventb.texteditor.ui.Images;
import org.eventb.texteditor.ui.editor.quickfix.DeclarationQuickFixes.Fix;
import org.eventb.texteditor.ui.editor.refactoring.EventBTokens;
import org.eventb.texteditor.ui.editor.refactoring.EventBTokens.Kind;
import org.eventb.texteditor.ui.editor.refactoring.EventBTokens.Token;
import org.eventb.texttools.Constants;

/**
 * Quick fixes (Ctrl+1) for keywords written in the wrong case
 * (<code>CONSTANTS</code>, <code>Axioms</code>) and for clause names of
 * classical B or other common mistakes (<code>OPERATIONS</code>,
 * <code>PROPERTIES</code>, <code>invariant</code>), e.g. in a pasted classical
 * B machine.
 * <p>
 * A word is only taken as a keyword at the beginning of a line or directly
 * behind another keyword, so that identifiers inside formulas (e.g. a carrier
 * set <code>END</code>) are not changed.
 * </p>
 */
public final class KeywordQuickFixes {

	/** keywords in lower case */
	private static final Set<String> KEYWORDS = new HashSet<String>();
	/** clause names of classical B and common mistakes, in lower case */
	private static final Map<String, String> ALIASES = new HashMap<String, String>();
	static {
		for (final String keyword : Constants.structural_keywords) {
			KEYWORDS.add(keyword);
		}
		alias(Constants.EVENTS, "operations", "operation");
		alias(Constants.INVARIANTS, "invariant");
		alias(Constants.AXIOMS, "properties", "property", "axiom");
		alias(Constants.CONSTANTS, "abstract_constants", "concrete_constants",
				"constant");
		alias(Constants.VARIABLES, "abstract_variables", "concrete_variables",
				"variable");
		alias(Constants.MACHINE, "refinement");
		alias(Constants.WHEN, "select");
		alias(Constants.WHERE, "pre");
	}

	private static void alias(final String keyword, final String... aliases) {
		for (final String alias : aliases) {
			ALIASES.put(alias, keyword);
		}
	}

	private KeywordQuickFixes() {
		// static only
	}

	/**
	 * @return the quick fixes for the word at the offset (empty if it is no
	 *         misspelled keyword)
	 */
	public static List<Fix> compute(final String text, final int offset) {
		final EventBTokens tokens = new EventBTokens(text);
		final int index = tokens.indexAt(offset);
		if (index < 0) {
			return Collections.emptyList();
		}
		final String replacement = replacement(text, tokens, index);
		if (replacement == null) {
			return Collections.emptyList();
		}

		final List<Fix> result = new ArrayList<Fix>();
		final Token token = tokens.get(index);
		final boolean isAlias = !replacement.equalsIgnoreCase(token.text);
		final String label = isAlias ? "Change '" + token.text
				+ "' to the Event-B keyword '" + replacement + "'"
				: "Change '" + token.text + "' to '" + replacement + "'";
		result.add(new Fix(label, image(replacement), new TextChange()
				.replace(token.offset, token.text.length(), replacement)));

		// all such keywords of the file at once
		final TextChange all = new TextChange();
		int count = 0;
		for (int i = 0; i < tokens.getTokens().size(); i++) {
			final String other = replacement(text, tokens, i);
			if (other != null) {
				final Token t = tokens.get(i);
				all.replace(t.offset, t.text.length(), other);
				count++;
			}
		}
		if (count > 1) {
			result.add(new Fix("Change all " + count
					+ " misspelled keywords in this file", image(replacement),
					all));
		}
		return result;
	}

	/**
	 * @return the keyword that should replace the token, or <code>null</code>
	 */
	private static String replacement(final String text,
			final EventBTokens tokens, final int index) {
		final Token token = tokens.get(index);
		if (token.kind != Kind.IDENTIFIER) {
			return null;
		}
		final String word = token.text;
		final String lower = word.toLowerCase(Locale.ROOT);
		final String replacement;
		if (KEYWORDS.contains(lower)) {
			if (lower.equals(word)) {
				return null; // correct keyword
			}
			replacement = lower;
		} else {
			replacement = ALIASES.get(lower);
		}
		if (replacement == null || !isKeywordPosition(text, tokens, index)) {
			return null;
		}
		return replacement;
	}

	/**
	 * A keyword starts a line or follows another (possibly misspelled)
	 * keyword on the same line, e.g. <code>ORDINARY EVENT</code>.
	 */
	private static boolean isKeywordPosition(final String text,
			final EventBTokens tokens, final int index) {
		if (index == 0) {
			return true;
		}
		final Token previous = tokens.get(index - 1);
		final String between = text.substring(previous.end(),
				tokens.get(index).offset);
		if (between.indexOf('\n') >= 0 || between.indexOf('\r') >= 0) {
			return true;
		}
		if (previous.kind != Kind.IDENTIFIER
				|| between.trim().length() > 0) {
			return false;
		}
		final String lower = previous.text.toLowerCase(Locale.ROOT);
		return KEYWORDS.contains(lower) || ALIASES.containsKey(lower);
	}

	private static String image(final String keyword) {
		if (Constants.CONSTANTS.equals(keyword)) {
			return Images.IMG_CONSTANT;
		}
		if (Constants.SETS.equals(keyword)) {
			return Images.IMG_CARRIER_SET;
		}
		if (Constants.AXIOMS.equals(keyword)) {
			return Images.IMG_AXIOM;
		}
		if (Constants.VARIABLES.equals(keyword)) {
			return Images.IMG_VARIABLE;
		}
		if (Constants.INVARIANTS.equals(keyword)) {
			return Images.IMG_INVARIANT;
		}
		if (Constants.THEOREM.equals(keyword)) {
			return Images.IMG_THEOREM;
		}
		if (Constants.EVENTS.equals(keyword) || Constants.EVENT.equals(keyword)) {
			return Images.IMG_EVENT;
		}
		if (Constants.WHERE.equals(keyword) || Constants.WHEN.equals(keyword)) {
			return Images.IMG_GUARD;
		}
		if (Constants.THEN.equals(keyword) || Constants.BEGIN.equals(keyword)) {
			return Images.IMG_ACTION;
		}
		if (Constants.MACHINE.equals(keyword)) {
			return Images.IMG_MACHINE;
		}
		if (Constants.CONTEXT.equals(keyword)) {
			return Images.IMG_CONTEXT;
		}
		if (Constants.REFINES.equals(keyword)) {
			return Images.IMG_REFINES;
		}
		return Images.IMG_EVENT;
	}
}
