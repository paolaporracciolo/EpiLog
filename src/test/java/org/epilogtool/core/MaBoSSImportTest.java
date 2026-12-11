package org.epilogtool.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;

import org.colomoto.biolqm.LogicalModel;
import org.epilogtool.FileUtils;
import org.epilogtool.io.FileIO;
import org.epilogtool.io.MaBoSSBndImport;
import org.junit.BeforeClass;
import org.junit.Test;

public class MaBoSSImportTest {

	// Node order in toy.bnd: Signal, A, B, C, On, Off
	private static LogicalModel model;

	@BeforeClass
	public static void loadModel() throws IOException {
		File bnd = FileUtils.getResource("testModels", "toy.bnd");
		model = FileIO.loadMaBoSSModel(bnd);
	}

	private static byte target(String node, int signal, int a, int b, int c) {
		int i = model.getComponents().indexOf(model.getComponent(node));
		return model.getTargetValue(i, new byte[] { (byte) signal, (byte) a, (byte) b, (byte) c, 0, 0 });
	}

	@Test
	public void nodesAndInputs() {
		assertEquals(6, model.getComponents().size());
		assertTrue(model.getComponent("Signal").isInput());
		assertFalse(model.getComponent("A").isInput());
		assertEquals(1, model.getComponent("A").getMax());
	}

	@Test
	public void rules() {
		// Input: keeps its value
		assertEquals(1, target("Signal", 1, 0, 0, 0));
		assertEquals(0, target("Signal", 0, 0, 0, 0));
		// A = Signal AND NOT B
		assertEquals(1, target("A", 1, 0, 0, 0));
		assertEquals(0, target("A", 1, 0, 1, 0));
		assertEquals(0, target("A", 0, 0, 0, 0));
		// B = A OR C
		assertEquals(1, target("B", 0, 0, 0, 1));
		assertEquals(0, target("B", 0, 0, 0, 0));
		// C = A XOR B
		assertEquals(1, target("C", 0, 1, 0, 0));
		assertEquals(0, target("C", 0, 1, 1, 0));
		// Constants
		assertEquals(1, target("On", 0, 0, 0, 0));
		assertEquals(0, target("Off", 1, 1, 1, 1));
	}

	@Test
	public void selfRuleIsInput() throws IOException {
		LogicalModel m = MaBoSSBndImport.fromText("node X { logic = (X); }\nnode Y { logic = !X; }");
		assertTrue(m.getComponent("X").isInput());
		assertFalse(m.getComponent("Y").isInput());
	}

	@Test
	public void errors() {
		String[] wrong = { "", "node X { logic = Z; }", "node X { logic = (X AND; }", "node X { logic = X ? 1 : 0; }" };
		for (String text : wrong) {
			try {
				MaBoSSBndImport.fromText(text);
				fail("No error for: " + text);
			} catch (IOException e) {
				// expected
			}
		}
	}
}
