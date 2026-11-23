/** 
 * (c) 2009 Lehrstuhl fuer Softwaretechnik und Programmiersprachen, 
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html) 
 * */

package org.eventb.texteditor.ui.build.ast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRewriteTarget;
import org.eclipse.swt.widgets.Display;
import org.eventb.emf.core.EventBNamedCommentedExpressionElement;
import org.eventb.emf.core.EventBElement;
import org.eventb.emf.core.EventBNamedCommentedComponentElement;
import org.eventb.emf.core.EventBNamedCommentedPredicateElement;
import org.eventb.emf.core.context.Context;
import org.eventb.emf.core.machine.Action;
import org.eventb.emf.core.machine.Machine;
import org.eventb.texteditor.ui.build.DocumentSnapshot;
import org.eventb.texteditor.ui.editor.EventBTextEditor;
import org.eventb.texttools.TextPositionUtil;
import org.eventb.texttools.model.texttools.TextRange;
import org.rodinp.keyboard.core.RodinKeyboardCore;

public class FormulaTranslator {
	private IDocument document;
	private EventBTextEditor editor;
	private final List<Replacement> pendingReplacements = new ArrayList<Replacement>();

	public void translateFormulas(
			final EventBNamedCommentedComponentElement astRoot,
			final IDocument document, final EventBTextEditor editor) {
		this.document = document;
		this.editor = editor;
		pendingReplacements.clear();

		// traverse tree using an iterator
		final TreeIterator<EObject> iterator = EcoreUtil.getAllContents(
				astRoot, false);

		if (astRoot instanceof Machine) {
			final MachineTranslateSwitch switcher = new MachineTranslateSwitch(
					this);
			while (iterator.hasNext()) {
				// visit node
				switcher.doSwitch(iterator.next());
			}
		} else if (astRoot instanceof Context) {
			final ContextTranslateSwitch switcher = new ContextTranslateSwitch(
					this);
			while (iterator.hasNext()) {
				// visit node
				switcher.doSwitch(iterator.next());
			}
		}

		applyReplacements();
	}

	public void replace(final EventBNamedCommentedPredicateElement predicate) {
		final String input = predicate.getPredicate();

		if (input != null) {
			final String translatedInput = translate(input);

			if (!input.equals(translatedInput)) {
				// replace in emf node
				predicate.setPredicate(translatedInput);
				final TextRange range = updatePosition(predicate, input,
						translatedInput);

				updateDocument(input, range);
			}
		}
	}

	public void replace(final EventBNamedCommentedExpressionElement expression) {
		final String input = expression.getExpression();

		if (input != null) {
			final String translatedInput = translate(input);

			if (!input.equals(translatedInput)) {
				// replace in emf node
				expression.setExpression(translatedInput);
				final TextRange range = updatePosition(expression, input,
						translatedInput);

				updateDocument(input, range);
			}
		}
	}

	public void replace(final Action action) {
		final String input = action.getAction();

		if (input != null) {
			final String translatedInput = translate(input);

			if (!input.equals(translatedInput)) {
				// replace in emf node
				action.setAction(translatedInput);
				final TextRange range = updatePosition(action, input,
						translatedInput);

				updateDocument(input, range);
			}
		}
	}

	private void updateDocument(final String input, final TextRange range) {
		if (range == null) {
			// no position information, cannot update the text
			return;
		}

		/*
		 * The text is translated when it is applied in the UI thread, because
		 * the handling of "{}" depends on the editor state at that time.
		 */
		pendingReplacements.add(new Replacement(range.getOffset(), input));
	}

	/**
	 * Writes all collected translations back into the editor's document.
	 * <p>
	 * All replacements of one build are applied together as one undoable
	 * change, and only if the document has not been modified since it was
	 * parsed. Otherwise the stored offsets would point to the wrong text and
	 * the user's input could be overwritten. In that case nothing is done;
	 * the next reconcile run will try again.
	 * </p>
	 */
	private void applyReplacements() {
		if (pendingReplacements.isEmpty() || editor == null) {
			return;
		}

		final List<Replacement> replacements = new ArrayList<Replacement>(
				pendingReplacements);
		pendingReplacements.clear();

		final DocumentSnapshot snapshot = document instanceof DocumentSnapshot ? (DocumentSnapshot) document
				: null;
		final IDocument target = snapshot != null ? snapshot.getOriginal()
				: document;
		final EventBTextEditor targetEditor = editor;

		final Runnable runnable = new Runnable() {
			@Override
			public void run() {
				if (!targetEditor.isEditorAlive()
						|| !targetEditor.isAutoTranslationActive()) {
					return;
				}
				if (snapshot != null && !snapshot.isUpToDate()) {
					return;
				}
				// only ever modify the document shown in the editor
				if (targetEditor.getDocumentProvider() == null
						|| target != targetEditor.getDocumentProvider()
								.getDocument(targetEditor.getEditorInput())) {
					return;
				}
				applyReplacements(targetEditor, target, replacements);
			}
		};

		if (Display.getCurrent() != null) {
			// we are in the UI thread already (e.g. while saving)
			runnable.run();
		} else {
			Display.getDefault().asyncExec(runnable);
		}
	}

	private static void applyReplacements(final EventBTextEditor editor,
			final IDocument target, final List<Replacement> replacements) {
		final int cursorOffset = editor.getCursorOffset();
		int newCursorOffset = cursorOffset;
		boolean changed = false;

		/*
		 * "{}" is translated to the empty set only when something follows it
		 * or the editor does not have the focus (any more). See
		 * translateForEditor().
		 */
		final boolean focused = editor.hasTextFocus();

		/*
		 * Apply from the end of the document to the beginning, so the offsets
		 * of the remaining replacements stay valid. (The translated text used
		 * to be padded with blanks to keep all offsets unchanged. Those blanks
		 * looked like text typed after "{}".)
		 */
		final List<Replacement> sorted = new ArrayList<Replacement>(
				replacements);
		Collections.sort(sorted, new Comparator<Replacement>() {
			@Override
			public int compare(final Replacement r1, final Replacement r2) {
				return Integer.compare(r2.offset, r1.offset);
			}
		});

		final IRewriteTarget rewriteTarget = editor.getAdapter(IRewriteTarget.class);
		if (rewriteTarget != null) {
			rewriteTarget.beginCompoundChange();
		}

		try {
			for (final Replacement replacement : sorted) {
				try {
					final int offset = replacement.offset;
					final int length = replacement.original.length();

					// only replace if the text is still what we parsed
					if (offset < 0 || offset + length > target.getLength()
							|| !replacement.original.equals(target.get(offset,
									length))) {
						continue;
					}

					// formulas do not include trailing blanks, look them up
					final char followingChar = offset + length < target
							.getLength() ? target.getChar(offset + length)
							: '\n';
					/*
					 * A blank or line break after the formula ends the last
					 * word, unless the user is still typing it.
					 */
					final boolean separatorFollows = Character.isWhitespace(followingChar)
							&& !(focused && cursorOffset == offset + length);
					final String translated = translateForEditor(
							replacement.original, followingChar, !focused,
							separatorFollows);
					if (translated.length() > length
							|| translated.equals(replacement.original)) {
						continue;
					}

					/*
					 * Replace only the changed part (e.g. "." by "\u00b7"),
					 * not the whole formula. Replacing text around the cursor
					 * moved the cursor to the end of the formula.
					 */
					int prefix = 0;
					while (prefix < translated.length()
							&& replacement.original.charAt(prefix) == translated
									.charAt(prefix)) {
						prefix++;
					}
					int suffix = 0;
					while (suffix < translated.length() - prefix
							&& replacement.original.charAt(length - 1 - suffix) == translated
									.charAt(translated.length() - 1 - suffix)) {
						suffix++;
					}
					final int start = offset + prefix;
					final int oldEnd = offset + length - suffix;
					final String newPart = translated.substring(prefix,
							translated.length() - suffix);

					target.replace(start, oldEnd - start, newPart);
					changed = true;

					// keep the cursor at the same position in the text
					if (newCursorOffset >= oldEnd) {
						newCursorOffset += newPart.length() - (oldEnd - start);
					} else if (newCursorOffset > start) {
						newCursorOffset = Math.min(newCursorOffset, start
								+ newPart.length());
					}
				} catch (final BadLocationException e) {
					// IGNORE, text changed in the meantime
				}
			}
		} finally {
			if (rewriteTarget != null) {
				rewriteTarget.endCompoundChange();
			}
		}

		/*
		 * Always restore the cursor: a replacement at the cursor moves it,
		 * even if the length of the text did not change.
		 */
		if (changed) {
			editor.setCurserOffset(newCursorOffset);
		}
	}

	private static final String EMPTY_SET_BRACES = "{}";

	/*
	 * Placeholder for "{}" that must not be translated yet. Characters from
	 * the Unicode private use area do not occur in Event-B text and are not
	 * touched by the Rodin keyboard translation.
	 */
	private static final String PROTECTED_BRACES = "\uE000\uE001";

	/**
	 * Translates the formula text like the Rodin keyboard, except that
	 * <code>{}</code> stays as it is while nothing follows it in its line (or
	 * <code>translateAllBraces</code> is set). Until something is typed after
	 * it, <code>{}</code> is usually the beginning of a set whose elements are
	 * entered next. The formula in the Rodin database is always translated
	 * completely.
	 *
	 * @param followingChar
	 *            the character after the formula in the document
	 */
	static String translateForEditor(final String input,
			final char followingChar, final boolean translateAllBraces,
			final boolean separatorFollows) {
		final StringBuilder protectedInput = new StringBuilder(input);
		if (!translateAllBraces) {
			int index = input.indexOf(EMPTY_SET_BRACES);
			while (index >= 0) {
				final int next = index + EMPTY_SET_BRACES.length();
				final char following = next < input.length() ? input.charAt(next) : followingChar;
				if (following == '\n' || following == '\r') {
					// nothing typed after "{}" yet
					protectedInput.replace(index, next, PROTECTED_BRACES);
				}
				index = input.indexOf(EMPTY_SET_BRACES, next);
			}
		}

		/*
		 * Formulas do not include the blank after them. The Rodin keyboard
		 * translates a word like "or" only when something follows it.
		 */
		if (separatorFollows) {
			protectedInput.append(' ');
		}
		String result = translate(protectedInput.toString());
		if (separatorFollows && result.endsWith(" ")) {
			result = result.substring(0, result.length() - 1);
		}
		return result.replace(PROTECTED_BRACES, EMPTY_SET_BRACES);
	}

	private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_']+");
	private static final char FIRST_PLACEHOLDER = '\uF000';
	private static final char LAST_PLACEHOLDER = '\uF8FF';

	/**
	 * Like {@link RodinKeyboardCore#translate(String)}, but words that the
	 * Rodin keyboard does not translate as a whole are hidden from it. The
	 * Rodin keyboard stops looking for a word like "or" when it finds it
	 * inside another word first, e.g. in "floor ∈ p or q".
	 */
	static String translate(final String input) {
		final Map<String, Character> placeholders = new HashMap<String, Character>();
		final StringBuilder protectedInput = new StringBuilder();
		final Matcher matcher = WORD.matcher(input);
		int last = 0;
		while (matcher.find()) {
			final String word = matcher.group();
			protectedInput.append(input, last, matcher.start());
			last = matcher.end();

			Character placeholder = placeholders.get(word);
			if (placeholder == null
					&& RodinKeyboardCore.translate(word).equals(word)) {
				final char next = (char) (FIRST_PLACEHOLDER + placeholders.size());
				if (next <= LAST_PLACEHOLDER && input.indexOf(next) < 0) {
					placeholder = next;
					placeholders.put(word, placeholder);
				}
			}
			protectedInput.append(placeholder != null ? String
					.valueOf(placeholder) : word);
		}
		protectedInput.append(input.substring(last));

		String result = RodinKeyboardCore.translate(protectedInput.toString());
		for (final Map.Entry<String, Character> entry : placeholders.entrySet()) {
			result = result.replace(String.valueOf(entry.getValue()),
					entry.getKey());
		}
		return result;
	}

	private static final class Replacement {
		final int offset;
		final String original;

		Replacement(final int offset, final String original) {
			this.offset = offset;
			this.original = original;
		}
	}

	private TextRange updatePosition(final EventBElement parent,
			final String oldContent, final String newContent) {
		final TextRange range = TextPositionUtil.getInternalPosition(parent,
				oldContent);
		if (range == null) {
			return null;
		}

		range.setLength(newContent.length());
		TextPositionUtil.replaceInternalPosition(parent, oldContent,
				newContent, range);

		return range;
	}
}
