package dexdiff;

import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static dexdiff.Flow.*;
import static dexdiff.Registers.*;
import static dexdiff.Structure.*;
import static dexdiff.Support.*;

/** Don't save recent searches. */
final class RecentSearches {
    /** Don't save recent searches: the extension's question, and the strings, kept class and list calls its three sites are found by. */
    static final String KEEP_SEARCH = "Lapp/morphe/extension/hushthreads/search/RecentSearches;->keep()Z";
    static final String REGISTER_RECENT = "fbsearch/register_recent_search_click/";
    static final List<String> REGISTER_PARAMETERS = List.of("Lcom/instagram/common/session/UserSession;", FEATURE_STRING, FEATURE_STRING, "I");
    static final String RECENT_CACHE = "RecentSearchCache", RECENT_CACHE_FAILED = "Error saving recent searches. Clearing results.";
    static final String MESSAGES_SEARCH = "Lcom/instagram/barcelona/messaging/search/data/BcnSlideSearchRepository;";
    static final String LIST_ADD_AT = "Ljava/util/List;->add(ILjava/lang/Object;)V";
    static final String ABSTRACT_LIST_ADD_AT = "Ljava/util/AbstractList;->add(ILjava/lang/Object;)V";

    /** Whether [m] takes [REGISTER_PARAMETERS] first and returns nothing. */
    static boolean featureSendsOneResult(Method m) {
        List<String> types = featureParams(m);
        return m.getReturnType().equals("V") && types.size() >= REGISTER_PARAMETERS.size()
                && types.subList(0, REGISTER_PARAMETERS.size()).equals(REGISTER_PARAMETERS);
    }

    /** 460's lambda sending the searches saved on the phone: where it starts a request, and its way out with nothing to send. */
    record SavedSearchUpload(FeatureFlow flow, int request, int exit) {}

    /**
     * The one other method sending [REGISTER_RECENT], a function of two objects. Its request is the
     * static call on the session two instructions ahead of the endpoint, and its way out is the one
     * static (Z, Function1)V call handed the boolean and the function that the request's path
     * carries, each written in the same place.
     */
    static SavedSearchUpload featureSavedSearchUpload(Map<String, List<Method>> clean) {
        Method upload = featureOne(featureHolders(clean, REGISTER_RECENT).stream().filter(m -> !featureSendsOneResult(m)).toList(),
                "the method sending \"" + REGISTER_RECENT + "\" for the searches saved on the phone,");
        String signature = featureSig(upload), object = "Ljava/lang/Object;";
        requireFeature(!AccessFlags.STATIC.isSet(upload.getAccessFlags()) && upload.getReturnType().equals(object)
                && featureParams(upload).equals(List.of(object, object)), signature + " has another shape");
        FeatureFlow flow = new FeatureFlow(upload);
        List<Instruction> body = flow.layout.instructions;
        int request = featureOne(java.util.stream.IntStream.range(0, body.size()).boxed()
                .filter(n -> body.get(n) instanceof ReferenceInstruction named && named.getReference() instanceof StringReference s
                        && s.getString().equals(REGISTER_RECENT)).toList(), "the endpoint in " + signature) - 2;
        requireFeature(request >= 0 && isStaticInvoke(body.get(request).getOpcode())
                && ((ReferenceInstruction) body.get(request)).getReference() instanceof MethodReference made
                && made.getParameterTypes().stream().map(Object::toString).toList().equals(REGISTER_PARAMETERS.subList(0, 1))
                && body.get(request + 1).getOpcode() == Opcode.MOVE_RESULT_OBJECT, signature + " doesn't start its request just before the endpoint");
        List<Integer> exits = new ArrayList<>();
        for (int n = 0; n < body.size(); n++) {
            if (!isStaticInvoke(body.get(n).getOpcode()) || !(((ReferenceInstruction) body.get(n)).getReference() instanceof MethodReference done)
                    || !done.getReturnType().equals("V")
                    || !done.getParameterTypes().stream().map(Object::toString).toList().equals(List.of("Z", "Lkotlin/jvm/functions/Function1;"))) continue;
            boolean same = true;
            for (int register : invokeRegisters(body.get(n))) {
                Set<Integer> handed = flow.reaching(n, register);
                if (handed.isEmpty() || handed.contains(-1) || !handed.equals(flow.reaching(request, register))) same = false;
            }
            if (same) exits.add(n);
        }
        return new SavedSearchUpload(flow, request, featureOne(exits, "the way out with nothing to send in " + signature + ","));
    }

    /**
     * The three writes Don't save recent searches stops first thing, found as the patch finds them: the
     * method sending [REGISTER_RECENT] for a result you open; the recent searches cache's add, in the one class holding both
     * [RECENT_CACHE] and [RECENT_CACHE_FAILED], the instance (Object)V method putting the entry at
     * the top of its list; and the messages search's add in [MESSAGES_SEARCH], its one instance void
     * method doing the same.
     */
    static List<Method> featureSearchSites(Map<String, List<Method>> clean) {
        Method register = featureOne(featureHolders(clean, REGISTER_RECENT).stream().filter(RecentSearches::featureSendsOneResult).toList(),
                "the method sending \"" + REGISTER_RECENT + "\" for a result you open,");
        Set<String> caches = new TreeSet<>();
        for (Method m : featureHolders(clean, RECENT_CACHE_FAILED)) caches.add(m.getDefiningClass());
        Set<String> named = new TreeSet<>();
        for (Method m : featureHolders(clean, RECENT_CACHE)) named.add(m.getDefiningClass());
        caches.retainAll(named);
        String cache = featureOne(new ArrayList<>(caches), "the recent searches cache holding \"" + RECENT_CACHE + "\" and \"" + RECENT_CACHE_FAILED + "\",");
        Method cacheAdd = featureTarget(clean, m -> m.getDefiningClass().equals(cache) && !AccessFlags.STATIC.isSet(m.getAccessFlags())
                && m.getReturnType().equals("V") && featureParams(m).equals(List.of("Ljava/lang/Object;"))
                && !callSites(instructions(m), LIST_ADD_AT).isEmpty(), "the recent searches cache's add");
        Method messagesAdd = featureTarget(clean, m -> m.getDefiningClass().equals(MESSAGES_SEARCH) && !AccessFlags.STATIC.isSet(m.getAccessFlags())
                && m.getReturnType().equals("V") && !callSites(instructions(m), ABSTRACT_LIST_ADD_AT).isEmpty(), "the messages search's add");
        return List.of(register, cacheAdd, messagesAdd);
    }

    /**
     * Don't save recent searches asks first thing in each of the three, into v0, and returns on a no
     * before anything is sent or saved. The lambda sending the saved searches asks where its request
     * starts, on every way there, into a register neither path reads, and on a no takes its own way
     * out. Nothing else in the host asks.
     */
    static void featureRecentSearches(Map<String, List<Method>> clean, Map<String, List<Method>> patched) {
        List<Method> sites = featureSearchSites(clean);
        Map<String, Integer> asked = new TreeMap<>();
        for (Method stock : sites) {
            String signature = featureSig(stock);
            asked.put(signature, 1);
            FeatureInsert ask = featureAskFirst(signature, KEEP_SEARCH, Opcode.IF_NEZ, List.of(Opcode.RETURN_VOID));
            featureBody(stock, featureMethod(patched, signature), 0, Map.of(), "", null, Map.of(0, ask));
        }
        SavedSearchUpload upload = featureSavedSearchUpload(clean);
        String lambda = featureSig(upload.flow().method);
        asked.put(lambda, 1);
        FeatureBlock askBeforeRequest = (now, at) -> {
            requireFeature(at + 2 < now.size() && isStaticInvoke(now.get(at).getOpcode()) && reference(now.get(at)).equals(KEEP_SEARCH)
                    && invokeRegisters(now.get(at)).length == 0 && now.get(at + 1).getOpcode() == Opcode.MOVE_RESULT,
                    lambda + " doesn't ask " + KEEP_SEARCH + " where its request starts");
            int borrowed = registerA(now.get(at + 1));
            featureScratch(upload.flow(), upload.request(), lambda + "'s question", borrowed);
            featureScratch(upload.flow(), upload.exit(), lambda + "'s question", borrowed);
            requireFeature(featureBranch(now.get(at + 2), Opcode.IF_EQZ, borrowed,
                    featureUnits(now, at + 2, at + 3 + upload.exit() - upload.request())), lambda + " doesn't leave its own way on a no");
            return 3;
        };
        featureBody(upload.flow().method, featureMethod(patched, lambda), 0, Map.of(), "", null, Map.of(upload.request(), askBeforeRequest));
        System.out.println("[diff] threads-feature dontSaveRecentSearches: asked in " + asked.keySet());
        featureHostCalls(patched, KEEP_SEARCH, asked);
    }

    /** Left out, the three and the lambda are as Threads shipped them and nothing in the host asks the extension. */
    static void featureOmittedRecentSearches(Map<String, List<Method>> clean, Map<String, List<Method>> patched) {
        featureHostCalls(patched, KEEP_SEARCH, Map.of());
        for (Method stock : featureSearchSites(clean)) featureShipped(patched, stock);
        featureShipped(patched, featureSavedSearchUpload(clean).flow().method);
    }
}
