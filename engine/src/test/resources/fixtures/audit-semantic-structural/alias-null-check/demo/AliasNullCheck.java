package demo;

import com.google.common.base.Preconditions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.commons.lang3.Validate;

public final class AliasNullCheck {
    private final Map<String, String> reqMap;
    private final List<String> elseList;
    private final List<String> elseGetList;
    private final StringBuilder castBuf;
    private final Map<String, String> guavaMap;
    private final List<String> commonsList;

    private final Object unmutatedObj;
    private final Map<String, String> unmutatedMap;
    private final Map<String, String> copiedMap;

    AliasNullCheck(
            Map<String, String> reqMap,
            List<String> elseList,
            List<String> elseGetList,
            Object rawBuf,
            Map<String, String> guavaMap,
            List<String> commonsList,
            Object unmutatedObj,
            Map<String, String> unmutatedMap,
            Map<String, String> srcMap) {
        this.reqMap = Objects.requireNonNull(reqMap, "reqMap");
        this.elseList = Objects.requireNonNullElse(elseList, new ArrayList<>());
        this.elseGetList = Objects.requireNonNullElseGet(elseGetList, ArrayList::new);
        this.castBuf = (StringBuilder) Objects.requireNonNull((rawBuf));
        this.guavaMap = Preconditions.checkNotNull(guavaMap);
        this.commonsList = Validate.notNull(commonsList, "commonsList");

        this.unmutatedObj = Objects.requireNonNull(unmutatedObj);
        this.unmutatedMap = Objects.requireNonNull(unmutatedMap);
        this.copiedMap = new HashMap<>(Objects.requireNonNull(srcMap));
    }

    void mutateAll() {
        reqMap.put("a", "1");
        elseList.add("b");
        elseGetList.add("c");
        castBuf.append("d");
        guavaMap.put("e", "2");
        commonsList.add("f");
        copiedMap.put("g", "3");
    }

    public static void main(String[] args) {
        var req = new HashMap<String, String>();
        var list1 = new ArrayList<String>();
        var list2 = new ArrayList<String>();
        var sb = new StringBuilder();
        var guava = new HashMap<String, String>();
        var commons = new ArrayList<String>();
        var unmutMap = new HashMap<String, String>();
        var src = new HashMap<String, String>();
        var holder = new AliasNullCheck(req, list1, list2, sb, guava, commons, new Object(), unmutMap, src);
        holder.mutateAll();
        System.out.println("" + req + list1 + list2 + sb + guava + commons + unmutMap + src);
    }
}
