package es.upm.dit.apsv.NQLTransportationOrderServer.model;

public class IntentDto {
  public String intent;   // READ_ONE | LIST | METRIC | HELP | FIELD
  public String truck;    // filtro
  public Integer st;      // filtro
  public String section;  // origin | dst | last | meta
  public String field;    // date | lat | long | toid | truck | st
  public String format;   // brief | json | count
}
