package com.qbook.reader

import org.junit.Assert.*
import org.junit.Test

class SectionNavigationTest {
    private val doc=Document(Book("test","Textbook","Author","Qbook"),
        listOf(Chapter("one","Chapter 1"),Chapter("two","Chapter 2")),
        readingPages=listOf(
            ReadingPage("1.1","First section","one",listOf("intro")),
            ReadingPage("1.2","Second section","one",listOf("lesson","exercise")),
            ReadingPage("2.1","Next chapter","two",listOf("next"))))

    @Test fun migratesChapterFractionsAndKeepsExplicitSectionPositions() {
        val migrated=doc.readingPosition(Position(chapterId="one",fraction=.75f))
        assertEquals("1.2",migrated.readingPageId)
        assertEquals(.5f,migrated.fraction,0f)
        assertEquals(migrated,doc.readingPosition(migrated))
        val last=doc.readingPosition(Position(chapterId="one",fraction=1f))
        assertEquals("1.2",last.readingPageId);assertEquals(1f,last.fraction,0f)
        val next=doc.readingPosition(migrated.copy(chapterId="two",fraction=0f))
        assertEquals("2.1",next.readingPageId)
        val removed=doc.readingPosition(Position(chapterId="one",readingPageId="removed-cover",fraction=.8f))
        assertEquals("1.1",removed.readingPageId);assertEquals(0f,removed.fraction,0f)
    }

    @Test fun findsSearchAndExerciseTargetsWithoutChangingQuestionMode() {
        val target=doc.readingPosition(Position(chapterId="two",readingPageId="2.1"),"exercise")
        assertEquals("one",target.chapterId);assertEquals("1.2",target.readingPageId)
        assertEquals(0f,target.fraction,0f)
        val question=Position(chapterId="one",questionId="exercise",questionMode=true,fraction=.4f)
        assertEquals(question,doc.readingPosition(question))
        assertEquals(question,doc.copy(readingPages=emptyList()).readingPosition(question))
    }

    @Test fun bookmarksAndSerializationDistinguishSectionsWithinOneChapter() {
        val first=Position(chapterId="one",readingPageId="1.1",fraction=.2f,updated=12L)
        val second=first.copy(readingPageId="1.2")
        assertFalse(samePlace(first,second))
        assertTrue(samePlace(first,first.copy(fraction=.21f)))
        assertEquals(first,Position.from(first.json()))
        assertEquals("",Position.from(org.json.JSONObject().put("chapterId","one")).readingPageId)
    }

    @Test fun switchingToQuestionsUsesTheCurrentProblemOrSolutionSection() {
        val book=doc.copy(questions=listOf("q1","q2","q3"),units=listOf(
            UnitContent("q1","One","one","","question","a1",emptyList()),
            UnitContent("q2","Two","one","","question","a2",emptyList()),
            UnitContent("q3","Three","two","","question",null,emptyList())
        ).associateBy{it.id},readingPages=listOf(
            ReadingPage("problem","Problem","one",listOf("q2","a2")),
            ReadingPage("solutions","Solutions","one",listOf("a1","a2")),
            ReadingPage("theory","Theory","two",listOf("lesson"))))
        assertEquals("q2",book.questionForPosition(Position(chapterId="one",readingPageId="problem",questionId="q1")))
        assertEquals("q2",book.questionForPosition(Position(chapterId="one",readingPageId="solutions",questionId="q2")))
        assertEquals("q1",book.questionForPosition(Position(chapterId="one",readingPageId="solutions",questionId="q3")))
        assertEquals("q3",book.questionForPosition(Position(chapterId="two",readingPageId="theory",questionId="q1")))
    }
}
