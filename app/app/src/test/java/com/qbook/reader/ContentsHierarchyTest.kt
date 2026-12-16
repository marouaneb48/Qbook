package com.qbook.reader

import org.junit.Assert.*
import org.junit.Test

class ContentsHierarchyTest {
    @Test fun equivalentMathInPrintBookmarksAndRepairedHeadings(){
        val original=ContentsHierarchy.key("3.2 A 2 − 1/Δ Bound")
        assertEquals(original,ContentsHierarchy.key("""3.2 A \(2-\frac{1}{\Delta}\) Bound"""))
        assertEquals(original,ContentsHierarchy.key("3.2 A 2-1/Delta Bound"))
        assertNotEquals(original,ContentsHierarchy.key("""3.2 A \(2-\frac{1}{\Gamma}\) Bound"""))
        assertNotEquals(original,ContentsHierarchy.key("3.2 A 2 − 2/Δ Bound"))
    }
    @Test fun repeatedBackMatterDoesNotEndAPart(){
        val titles=listOf("Part I First","1 Basics","1.1 Model","References","2 Methods","Exercises","References",
            "Part II Second","3 Results","Exercises","Appendix A Notes","A.1 Detail","Index")
        val flat=List(titles.size){-1}
        assertEquals(listOf(-1,0,1,1,0,4,4,-1,7,8,-1,10,-1),
            ContentsHierarchy.parents(titles,flat,List(titles.size){null}))
    }
    @Test fun numberDoesNotCrossAnUnrelatedChapterOrReopenAClosedBranch(){
        val titles=listOf("1 Concepts","1.1 Data","2 Tools","1.2 Earlier","3 Results","3.1 Data","References")
        assertEquals(listOf(-1,0,-1,-1,-1,4,-1),
            ContentsHierarchy.parents(titles,listOf(-1,0,-1,2,-1,-1,-1),listOf(null,0,null,0,null,null,null)))
    }
    @Test fun uniqueFinalBibliographyStaysIndependent(){
        val titles=listOf("Part IV Algorithms","Chapter 12 Summary","12.1 Scope","Bibliography","Index")
        assertEquals(listOf(-1,0,1,-1,-1),
            ContentsHierarchy.parents(titles,List(5){-1},List(5){null}))
    }
    @Test fun matchByBookmarkIdAndNearestIncludedAncestor(){
        val nodes=listOf(
            ScienceHeading("part",null,"Part I: Methods","p0",2),
            ScienceHeading("ch","part","Chapter 1: Learning","p1",3),
            ScienceHeading("hidden","ch","Technical note","p2",4),
            ScienceHeading("r1","hidden","References","p3",5),
            ScienceHeading("next","part","Chapter 2: Testing","p4",6),
            ScienceHeading("r2","next","References","p5",7))
        val ref=listOf("ch","ch","r1","next","r2")
        val titles=listOf("Part I Methods","1 Learning","References","2 Testing","References")
        val rows=ref.mapIndexed{i,k->nodes.single{it.id==k}.copy(id="pr-$i",title=titles[i],parent=null,
            folio=if(i==0)"" else i.toString())}
        val fixed=ContentsHierarchy.reconcile(rows,ref,nodes)
        assertEquals(titles,fixed.map{it.title})
        assertEquals(listOf(null,"pr-0","pr-1","pr-0","pr-3"),fixed.map{it.parent})
        assertEquals(listOf(2,3,5,6,7),fixed.map{it.pdf})
    }
}
