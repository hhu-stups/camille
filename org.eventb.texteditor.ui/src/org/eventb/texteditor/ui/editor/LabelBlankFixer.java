/**
 * (c) 2009 Lehrstuhl fuer Softwaretechnik und Programmiersprachen,
 * Heinrich Heine Universitaet Duesseldorf
 * This software is licenced under EPL 1.0 (http://www.eclipse.org/org/documents/epl-v10.html)
 * */

package org.eventb.texteditor.ui.editor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import org.eventb.core.IContextRoot;
import org.eventb.core.IEvent;
import org.eventb.core.ILabeledElement;
import org.eventb.core.IMachineRoot;
import org.eventb.core.IRefinesEvent;
import org.eventb.core.IRefinesMachine;
import org.eventb.texteditor.ui.TextEditorPlugin;
import org.rodinp.core.IRodinFile;
import org.rodinp.core.IRodinProject;
import org.rodinp.core.RodinCore;
import org.rodinp.core.RodinDBException;

/**
 * Rodin accepts labels that contain blanks (e.g. <code>inv 1</code>), but the
 * Camille syntax does not (<code>@inv 1 x &gt; 0</code> is the label
 * <code>inv</code> with the formula <code>1 x &gt; 0</code>). When such a
 * component is opened, the user is asked to replace the blanks by  <code>_</code>.
 */
public final class LabelBlankFixer {

	private LabelBlankFixer() {
		// utility class
	}

	/**
	 * Labels the user did not want to rename (per file), so that reloading
	 * the component does not ask again.
	 */
	private static final Map<IFile, Set<String>> DECLINED = new HashMap<IFile, Set<String>>();

	/**
	 * Checks the labels of the component and offers to rename them. Called
	 * before the editor loads (or reloads) the text.
	 */
	public static void check(final IFile file) {
		final Display display = PlatformUI.getWorkbench().getDisplay();
		if (Display.getCurrent() == null) {
			display.syncExec(new Runnable() {
				@Override
				public void run() {
					check(file);
				}
			});
			return;
		}
		check(display.getActiveShell(), file);
	}

	private static void check(final Shell shell, final IFile file) {
		try {
			final IRodinFile rodinFile = RodinCore.valueOf(file);
			if (rodinFile == null || !rodinFile.exists()) {
				return;
			}

			final Map<ILabeledElement, String> renames = new LinkedHashMap<ILabeledElement, String>();
			if (rodinFile.getRoot() instanceof IMachineRoot) {
				final IMachineRoot machine = (IMachineRoot) rodinFile.getRoot();
				collect(renames, machine.getInvariants(), machine.getVariants());
				collect(renames, machine.getEvents());
				for (final IEvent event : machine.getEvents()) {
					collect(renames, event.getGuards(), event.getActions(),
							event.getWitnesses());
				}
			} else if (rodinFile.getRoot() instanceof IContextRoot) {
				collect(renames, ((IContextRoot) rodinFile.getRoot()).getAxioms());
			}
			final Set<String> labels = new HashSet<String>();
			for (final ILabeledElement element : renames.keySet()) {
				labels.add(element.getLabel());
			}
			if (renames.isEmpty()) {
				DECLINED.remove(file);
				return;
			}
			if (labels.equals(DECLINED.get(file))) {
				return;
			}

			final StringBuilder list = new StringBuilder();
			for (final Map.Entry<ILabeledElement, String> entry : renames
					.entrySet()) {
				list.append("\n    ").append(entry.getKey().getLabel())
						.append("  →  ").append(entry.getValue());
			}
			final boolean rename = MessageDialog.openQuestion(shell,
					"Labels with Blanks", file.getName()
							+ " contains labels with blanks, which is not supported by the Camille editor:" + list
							+ "\n\nReplace the blanks by '_'?"
							+ "\n\nThe proof obligations of these elements get"
							+ " new names, so their existing proofs are lost."
							+ "\nIf you do not rename them, do not save the"
							+ " component in the Camille editor: the labels"
							+ " and formulas would be changed.");
			if (rename) {
				DECLINED.remove(file);
				rename(rodinFile, renames);
			} else {
				DECLINED.put(file, labels);
			}
		} catch (final CoreException e) {
			TextEditorPlugin.getPlugin().getLog()
					.warn("Could not check the labels of " + file.getName(), e);
		}
	}

	/**
	 * Adds the elements with blanks in their labels; the labels of the given
	 * elements must be unique among each other (one scope).
	 */
	private static void collect(final Map<ILabeledElement, String> renames,
			final ILabeledElement[]... scope) throws RodinDBException {
		final List<ILabeledElement> elements = new ArrayList<ILabeledElement>();
		for (final ILabeledElement[] part : scope) {
			elements.addAll(Arrays.asList(part));
		}

		final Set<String> used = new HashSet<String>();
		for (final ILabeledElement element : elements) {
			if (element.hasLabel()) {
				used.add(element.getLabel());
			}
		}

		for (final ILabeledElement element : elements) {
			if (!element.hasLabel()) {
				continue;
			}
			final String label = element.getLabel();
			if (!label.matches(".*\\s.*")) {
				continue;
			}
			final String base = label.trim().replaceAll("\\s+", "_");
			String newLabel = base;
			for (int i = 2; newLabel.isEmpty() || used.contains(newLabel); i++) {
				newLabel = base + "_" + i;
			}
			used.add(newLabel);
			renames.put(element, newLabel);
		}
	}

	private static void rename(final IRodinFile rodinFile,
			final Map<ILabeledElement, String> renames)
			throws RodinDBException {
		RodinCore.run(new org.eclipse.core.resources.IWorkspaceRunnable() {
			@Override
			public void run(final IProgressMonitor monitor)
					throws CoreException {
				for (final Map.Entry<ILabeledElement, String> entry : renames
						.entrySet()) {
					final ILabeledElement element = entry.getKey();
					if (element instanceof IEvent) {
						renameEventReferences(rodinFile, element.getLabel(),
								entry.getValue(), monitor);
					}
					element.setLabel(entry.getValue(), monitor);
				}
				rodinFile.save(monitor, false);
			}
		}, null);
	}

	/**
	 * Machines refining this one refer to its events by their labels.
	 */
	private static void renameEventReferences(final IRodinFile machineFile,
			final String oldLabel, final String newLabel,
			final IProgressMonitor monitor) throws RodinDBException {
		final IRodinProject project = machineFile.getRodinProject();
		final String machineName = machineFile.getBareName();
		for (final IMachineRoot other : project
				.getRootElementsOfType(IMachineRoot.ELEMENT_TYPE)) {
			boolean refines = false;
			for (final IRefinesMachine clause : other.getRefinesClauses()) {
				refines |= clause.hasAbstractMachineName()
						&& machineName.equals(clause.getAbstractMachineName());
			}
			if (!refines) {
				continue;
			}
			boolean changed = false;
			for (final IEvent event : other.getEvents()) {
				for (final IRefinesEvent clause : event.getRefinesClauses()) {
					if (clause.hasAbstractEventLabel()
							&& oldLabel.equals(clause.getAbstractEventLabel())) {
						clause.setAbstractEventLabel(newLabel, monitor);
						changed = true;
					}
				}
			}
			if (changed) {
				other.getRodinFile().save(monitor, false);
			}
		}
	}
}
